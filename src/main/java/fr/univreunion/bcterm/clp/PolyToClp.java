package fr.univreunion.bcterm.clp;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import java.math.BigInteger;

import apron.Coeff;
import apron.Lincons1;
import apron.Linterm1;
import apron.MpqScalar;
import apron.Scalar;

import gmp.Mpq;

import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;

/**
 * Translates a path-length polyhedron into CLP(PL) constraint text.
 *
 * <p>This is the bridge that lets the polyhedral, paper-faithful path-length
 * machinery (Spoto-Mesnard-Payet TOPLAS 2010, §5 — {@link PLPolyhedron} and the
 * Def 37 denotations) drive the CLP(PL) export of Def 53.  Each block's
 * composed denotation {@code c = [[ins1]] ;^PL … ;^PL [[insw]]} is a single
 * {@link PLPolyhedron} relating the block's input variables to its output
 * variables; this class renders the constraints of {@code c} as the
 * {@code {…}} block of a Def 53 clause (5)/(6).
 *
 * <p>Variable mapping follows the paper's distinct input/output convention
 * ({@code ľ}/{@code š} vs {@code l̂}/{@code ŝ}, Fig 15): the internal Apron
 * names {@code li_k}/{@code si_k}/{@code lo_k}/{@code so_k} are rendered with
 * caller-supplied prefixes (e.g. {@code "LI"}, {@code "SI"}, {@code "LO"},
 * {@code "SO"}).
 */
public final class PolyToClp {

    private PolyToClp() {}

    /**
     * Renders the constraints of {@code c} as a list of Prolog-syntax linear
     * constraints over the renamed variables.
     *
     * @param c       composed path-length polyhedron
     * @param inLoc   prefix for input locals {@code li_k}  (e.g. {@code "LI"})
     * @param inStk   prefix for input stack  {@code si_k}  (e.g. {@code "SI"})
     * @param outLoc  prefix for output locals {@code lo_k} (e.g. {@code "LO"})
     * @param outStk  prefix for output stack  {@code so_k} (e.g. {@code "SO"})
     * @return one string per constraint, e.g. {@code "LI0 - LO0 - 2 >= 0"};
     *         empty when {@code c} is the universe (no constraints)
     */
    public static List<String> constraints(PLPolyhedron c,
            String inLoc, String inStk, String outLoc, String outStk) {
        List<String> out = new ArrayList<String>();
        for (Lincons1 lc : c.toLincons()) {
            String s = render(lc, inLoc, inStk, outLoc, outStk);
            if (s != null) out.add(s);
        }
        return out;
    }

    /**
     * Compacted rendering: output variables that the polyhedron equates to an
     * input variable or a constant are eliminated (the equality is dropped and
     * the output is represented by that input/constant), exactly as a
     * value-threaded encoding would.  This keeps the emitted constraint set small
     * — important because the affine backend's boolean term-condition computation
     * is costly on verbose programs full of {@code LOk = LIk} identities.
     */
    public static final class Emitted {
        /** Compacted linear constraints. */
        public final List<String> constraints;
        /** Representative to use for each output variable in a successor atom
         *  ({@code "LO0" -> "LI0"} / {@code "1"} / {@code "LO0"}). */
        public final Map<String, String> outRepr;

        Emitted(List<String> constraints, Map<String, String> outRepr) {
            this.constraints = constraints;
            this.outRepr = outRepr;
        }

        /** Representative for an output var name, defaulting to itself. */
        public String repr(String outVar) {
            String r = outRepr.get(outVar);
            return r != null ? r : outVar;
        }
    }

    /** Compacts {@code c} into constraints + output-variable representatives. */
    public static Emitted emit(PLPolyhedron c,
            String inLoc, String inStk, String outLoc, String outStk) {
        Lincons1[] cons = c.toLincons();

        // Pass 1: find output-variable definitions (Ovar = Ivar  or  Ovar = const).
        Map<String, String> repr = new HashMap<String, String>();
        Set<Integer> defining = new HashSet<Integer>();   // indices of dropped EQ defs
        for (int ci = 0; ci < cons.length; ci++) {
            Lincons1 lc = cons[ci];
            if (lc.getKind() != Lincons1.EQ) continue;
            String[] def = asOutputDefinition(lc, inLoc, inStk, outLoc, outStk);
            if (def != null && !repr.containsKey(def[0])) {
                repr.put(def[0], def[1]);
                defining.add(ci);
            }
        }
        // Resolve chains (Ovar -> Ovar' -> Ivar).
        for (String k : new ArrayList<String>(repr.keySet())) {
            String v = repr.get(k);
            int guard = 0;
            while (repr.containsKey(v) && guard++ < 16) v = repr.get(v);
            repr.put(k, v);
        }

        // Pass 2: render remaining constraints, substituting output reprs.
        List<String> out = new ArrayList<String>();
        for (int ci = 0; ci < cons.length; ci++) {
            if (defining.contains(ci)) continue;
            String s = render(cons[ci], inLoc, inStk, outLoc, outStk, repr);
            if (s != null) out.add(s);
        }
        return new Emitted(out, repr);
    }

    /**
     * If {@code lc} is {@code Ovar = Ivar} or {@code Ovar = const} with {@code Ovar}
     * an output variable and the right-hand side an input variable or constant,
     * returns {@code [Ovar, repr]}; else {@code null}.
     */
    private static String[] asOutputDefinition(Lincons1 lc,
            String inLoc, String inStk, String outLoc, String outStk) {
        Linterm1[] terms = lc.getLinterms();
        Long cstL = scalarToLong(lc.getCst());
        if (cstL == null) return null;   // unreadable constant: not a definition
        long cst = cstL.longValue();
        List<String> names = new ArrayList<String>();
        List<Long> coeffs = new ArrayList<Long>();
        for (Linterm1 t : terms) {
            Long co = scalarToLong(t.getCoefficient());
            if (co == null) return null; // unreadable coefficient: not a definition
            if (co.longValue() == 0) continue;
            names.add(t.getVariable().toString());
            coeffs.add(co);
        }
        if (names.size() == 1) {
            // Ovar*co + cst = 0  → Ovar = -cst/co
            if (Math.abs(coeffs.get(0)) != 1) return null;
            String raw = names.get(0);
            if (!isOutput(raw)) return null;
            long val = -cst / coeffs.get(0);
            return new String[]{mapVar(raw, inLoc, inStk, outLoc, outStk), Long.toString(val)};
        }
        if (names.size() == 2 && cst == 0) {
            // a*x + b*y = 0 with {a,b} = {+1,-1}  → x = y
            long c0 = coeffs.get(0), c1 = coeffs.get(1);
            if (Math.abs(c0) != 1 || Math.abs(c1) != 1 || c0 == c1) return null;
            String r0 = names.get(0), r1 = names.get(1);
            // pick the output as the defined var, the other as representative
            if (isOutput(r0) && !isOutput(r1)) {
                return new String[]{mapVar(r0, inLoc, inStk, outLoc, outStk),
                        mapVar(r1, inLoc, inStk, outLoc, outStk)};
            }
            if (isOutput(r1) && !isOutput(r0)) {
                return new String[]{mapVar(r1, inLoc, inStk, outLoc, outStk),
                        mapVar(r0, inLoc, inStk, outLoc, outStk)};
            }
        }
        return null;
    }

    private static boolean isOutput(String rawName) {
        return rawName.startsWith("lo") || rawName.startsWith("so");
    }

    /**
     * Renders the constraints of {@code c} mapping each internal variable name
     * ({@code "li"+k}, {@code "so"+k}, …) directly to a caller-supplied CLP term
     * via {@code nameMap}. An unmapped variable is dropped (its column is treated
     * as existentially projected — sound for an injected upper bound because we
     * only emit constraints over the mapped dimensions). Mapped terms that are
     * integer literals are folded into the constant.
     *
     * <p>Used to inject a Def 51 callee return summary {@code PL_{argc,0→0,1}}
     * at a call site: {@code li_k → actual arg path length}, {@code so0 → RET}.
     */
    public static List<String> constraintsMapped(PLPolyhedron c, Map<String, String> nameMap) {
        List<String> out = new ArrayList<String>();
        for (Lincons1 lc : c.toLincons()) {
            String s = renderMapped(lc, nameMap);
            if (s != null) out.add(s);
        }
        return out;
    }

    private static String renderMapped(Lincons1 lc, Map<String, String> nameMap) {
        Linterm1[] terms = lc.getLinterms();
        Long cstL = scalarToLong(lc.getCst());
        if (cstL == null) return null;         // unreadable constant: drop the constraint
        long cst = cstL.longValue();
        Map<String, Long> acc = new java.util.LinkedHashMap<String, Long>();
        for (Linterm1 t : terms) {
            Long coL = scalarToLong(t.getCoefficient());
            if (coL == null) return null;      // unreadable coefficient: drop the constraint
            long co = coL.longValue();
            if (co == 0) continue;
            String mapped = nameMap.get(t.getVariable().toString());
            if (mapped == null) return null;   // constraint touches an unmapped var: skip
            if (isInteger(mapped)) {
                cst += co * Long.parseLong(mapped);
            } else {
                Long prev = acc.get(mapped);
                acc.put(mapped, (prev == null ? 0L : prev) + co);
            }
        }
        StringBuilder lhs = new StringBuilder();
        boolean first = true, any = false;
        for (Map.Entry<String, Long> e : acc.entrySet()) {
            if (e.getValue() == 0) continue;
            any = true;
            appendTerm(lhs, first, e.getValue(), e.getKey());
            first = false;
        }
        if (cst != 0 || !any) { appendConst(lhs, first, cst); first = false; }
        if (lhs.length() == 0) lhs.append('0');
        String op = opOf(lc.getKind());
        if (op == null) return null;
        if (!any && isTriviallyTrue(cst, lc.getKind())) return null;
        return lhs + " " + op + " 0";
    }

    // =========================================================================
    // Rendering
    // =========================================================================

    private static String render(Lincons1 lc, String inLoc, String inStk,
                                 String outLoc, String outStk) {
        return render(lc, inLoc, inStk, outLoc, outStk, java.util.Collections.<String, String>emptyMap());
    }

    /**
     * Renders a constraint, substituting output variables by their representative
     * (from {@code repr}) and folding any resulting integer constants.
     */
    private static String render(Lincons1 lc, String inLoc, String inStk,
                                 String outLoc, String outStk, Map<String, String> repr) {
        Linterm1[] terms = lc.getLinterms();
        Long cstL = scalarToLong(lc.getCst());
        if (cstL == null) return null;   // unreadable constant: drop the constraint
        long cst = cstL.longValue();

        // Accumulate coefficients per CLP variable name (after mapping + repr),
        // folding integer-constant representatives into cst.
        Map<String, Long> acc = new java.util.LinkedHashMap<String, Long>();
        for (Linterm1 t : terms) {
            Long coL = scalarToLong(t.getCoefficient());
            if (coL == null) return null;   // unreadable coefficient: drop the constraint
            long co = coL.longValue();
            if (co == 0) continue;
            String name = mapVar(t.getVariable().toString(), inLoc, inStk, outLoc, outStk);
            String r = repr.get(name);
            if (r != null) name = r;
            if (isInteger(name)) {
                cst += co * Long.parseLong(name);
            } else {
                Long prev = acc.get(name);
                acc.put(name, (prev == null ? 0L : prev) + co);
            }
        }

        StringBuilder lhs = new StringBuilder();
        boolean first = true;
        boolean any = false;
        for (Map.Entry<String, Long> e : acc.entrySet()) {
            if (e.getValue() == 0) continue;
            any = true;
            appendTerm(lhs, first, e.getValue(), e.getKey());
            first = false;
        }
        if (cst != 0 || !any) {
            appendConst(lhs, first, cst);
            first = false;
        }
        if (lhs.length() == 0) lhs.append('0');

        String op = opOf(lc.getKind());
        if (op == null) return null; // skip EQMOD/DISEQ (not produced by our polyhedra)
        // Drop trivially-true constraints (e.g. "0 >= 0", "0 = 0").
        if (!any && isTriviallyTrue(cst, lc.getKind())) return null;
        return lhs + " " + op + " 0";
    }

    private static boolean isInteger(String s) {
        if (s.isEmpty()) return false;
        int i = (s.charAt(0) == '-') ? 1 : 0;
        if (i == s.length()) return false;
        for (; i < s.length(); i++) if (!Character.isDigit(s.charAt(i))) return false;
        return true;
    }

    private static boolean isTriviallyTrue(long cst, int kind) {
        if (kind == Lincons1.EQ)    return cst == 0;
        if (kind == Lincons1.SUPEQ) return cst >= 0;
        if (kind == Lincons1.SUP)   return cst > 0;
        return false;
    }

    private static void appendTerm(StringBuilder sb, boolean first, long co, String name) {
        long mag = Math.abs(co);
        if (first) {
            if (co < 0) sb.append("-");
        } else {
            sb.append(co < 0 ? " - " : " + ");
        }
        if (mag == 1) {
            sb.append(name);
        } else {
            sb.append(mag).append('*').append(name);
        }
    }

    private static void appendConst(StringBuilder sb, boolean first, long cst) {
        long mag = Math.abs(cst);
        if (first) {
            sb.append(cst < 0 ? "-" + mag : Long.toString(mag));
        } else {
            sb.append(cst < 0 ? " - " : " + ").append(mag);
        }
    }

    private static String opOf(int kind) {
        if (kind == Lincons1.EQ)    return "=";
        if (kind == Lincons1.SUPEQ) return ">=";
        if (kind == Lincons1.SUP)   return ">";
        return null;
    }

    /** Maps internal {@code li_k/si_k/lo_k/so_k} names to the renamed CLP names. */
    private static String mapVar(String name, String inLoc, String inStk,
                                 String outLoc, String outStk) {
        if (name.length() < 3) return name;
        String prefix = name.substring(0, 2);
        String idx = name.substring(2);
        if ("li".equals(prefix)) return inLoc + idx;
        if ("si".equals(prefix)) return inStk + idx;
        if ("lo".equals(prefix)) return outLoc + idx;
        if ("so".equals(prefix)) return outStk + idx;
        return name;
    }

    /**
     * Reads an integer-valued Apron coefficient exactly, or {@code null} when it has
     * no single exact {@code long} value (an interval coefficient, an infinity, a
     * non-integral rational, an overflow). Callers must then drop the <em>whole</em>
     * constraint: removing a conjunct only weakens the relation, which is sound.
     * The previous rounding path ({@code Math.round} on a {@code double}) silently
     * altered coefficients beyond 2^53, and an interval coefficient was emitted as
     * 0 — both rewrite the constraint into a different, unrelated one.
     */
    private static Long scalarToLong(Coeff c) {
        if (c instanceof MpqScalar) {          // Polka's scalar type: exact rational
            MpqScalar s = (MpqScalar) c;
            if (s.isInfty() != 0) return null;
            Mpq q = s.get();
            if (!q.getDen().bigIntegerValue().equals(BigInteger.ONE)) return null;
            try {
                return Long.valueOf(q.getNum().bigIntegerValue().longValueExact());
            } catch (ArithmeticException overflow) {
                return null;
            }
        }
        if (c instanceof Scalar) {             // Double/Mpfr: not produced by Polka
            Scalar s = (Scalar) c;
            if (s.isInfty() != 0) return null;
            double[] d = new double[1];
            boolean exact = s.toDouble(d, 0) == 0;
            if (!exact || d[0] != Math.rint(d[0]) || Math.abs(d[0]) >= 0x1p63) return null;
            return Long.valueOf((long) d[0]);
        }
        return null;                           // interval coefficient: no single value
    }
}
