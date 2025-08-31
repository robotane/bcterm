package fr.univreunion.bcterm.clp;

import java.util.ArrayList;
import java.util.List;

import apron.Coeff;
import apron.Lincons1;
import apron.Linterm1;
import apron.Scalar;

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

    // =========================================================================
    // Rendering
    // =========================================================================

    private static String render(Lincons1 lc, String inLoc, String inStk,
                                 String outLoc, String outStk) {
        Linterm1[] terms = lc.getLinterms();
        long cst = scalarToLong(lc.getCst());

        StringBuilder lhs = new StringBuilder();
        boolean first = true;
        boolean any = false;
        for (Linterm1 t : terms) {
            long co = scalarToLong(t.getCoefficient());
            if (co == 0) continue;
            any = true;
            String name = mapVar(t.getVariable().toString(), inLoc, inStk, outLoc, outStk);
            appendTerm(lhs, first, co, name);
            first = false;
        }
        if (cst != 0 || !any) {
            appendConst(lhs, first, cst);
            first = false;
        }
        if (lhs.length() == 0) {
            // 0 OP 0 — tautology/contradiction; keep only contradictions visible
            lhs.append('0');
        }

        String op = opOf(lc.getKind());
        if (op == null) return null; // skip EQMOD/DISEQ (not produced by our polyhedra)
        return lhs + " " + op + " 0";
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

    /** Reads an integer-valued Apron coefficient (our constraints are integral). */
    private static long scalarToLong(Coeff c) {
        if (c instanceof Scalar) {
            double[] d = new double[1];
            ((Scalar) c).toDouble(d, 0);
            return Math.round(d[0]);
        }
        return 0;
    }
}
