package fr.univreunion.bcterm.rank;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.ItsLinearConstraint;
import fr.univreunion.bcterm.its.ItsLinearExpression;
import fr.univreunion.bcterm.its.ItsLocation;
import fr.univreunion.bcterm.its.ItsTransition;

/**
 * Reads an {@link IntegerTransitionSystem} from the KoAT / KITTeL integer
 * transition-system text format — the exact inverse of {@link
 * fr.univreunion.bcterm.its.KoatPrinter}. This makes the in-house ranking solver
 * a standalone tool: it consumes the same {@code .koat} files iRankFinder / KoAT
 * do, so any front-end able to emit KoAT can be ranked without going through the
 * BCTerm bytecode pipeline.
 *
 * <p>Accepted shape (whitespace-tolerant, one rule per line):
 * <pre>
 * (GOAL COMPLEXITY)                       % ignored
 * (STARTTERM (FUNCTIONSYMBOLS koat_init)) % start functor
 * (VAR LI0 LI1 SI0 ...)                   % uniform state variables
 * (RULES
 *   src(LI0, LI1, SI0) -&gt; tgt(LO0, LI1 - 1, SO0) :|: LI0 - LO0 - 1 = 0 &amp;&amp; LI1 &gt;= 0
 *   ...
 * )
 * </pre>
 *
 * <p>All locations share the {@code (VAR …)} list as their formal arguments
 * (KoatPrinter emits a uniform frame); a rule's right-hand arguments are the
 * transition {@link ItsTransition#updates() updates} and the {@code :|:} part its
 * guard. Update variables not in {@code (VAR …)} are fresh / nondeterministic,
 * exactly the relational step a path-length relation needs.
 */
public final class KoatParser {

    private KoatParser() {}

    /** The parsed system plus the start functor declared by {@code (STARTTERM …)}. */
    public static final class Parsed {
        public final IntegerTransitionSystem its;
        public final String start;
        Parsed(IntegerTransitionSystem its, String start) {
            this.its = its;
            this.start = start;
        }
    }

    private static final Pattern VAR =
            Pattern.compile("\\(VAR\\s+([^)]*)\\)");
    private static final Pattern STARTTERM =
            Pattern.compile("\\(STARTTERM\\s*\\(FUNCTIONSYMBOLS\\s+([^)\\s]+)\\s*\\)\\s*\\)");

    /** Parses the whole KoAT text. */
    public static Parsed parse(String text) {
        List<String> vars = new ArrayList<String>();
        Matcher vm = VAR.matcher(text);
        if (vm.find()) {
            for (String v : vm.group(1).trim().split("\\s+")) {
                if (!v.isEmpty()) vars.add(v);
            }
        }
        String start = null;
        Matcher sm = STARTTERM.matcher(text);
        if (sm.find()) start = sm.group(1).trim();

        IntegerTransitionSystem its =
                new IntegerTransitionSystem("parsed", start == null ? "" : start);
        Map<String, ItsLocation> locs = new LinkedHashMap<String, ItsLocation>();

        for (String raw : text.split("\\R")) {
            String line = stripComment(raw).trim();
            if (line.isEmpty() || !line.contains("->")) continue;
            // Skip structural tokens that may share a line (defensive; KoatPrinter
            // puts each rule on its own line).
            if (line.startsWith("(") && !looksLikeRule(line)) continue;
            ItsTransition t = parseRule(line, vars, locs);
            if (t != null) its.addTransition(t);
        }
        for (ItsLocation l : locs.values()) its.addLocation(l);
        // addTransition may have registered locations lazily in some models; ensure
        // every endpoint exists as a location (idempotent).
        return new Parsed(its, start);
    }

    private static boolean looksLikeRule(String line) {
        int arrow = line.indexOf("->");
        return arrow > 0 && line.indexOf('(') >= 0 && line.indexOf('(') < arrow;
    }

    private static String stripComment(String line) {
        // KITTeL/KoAT line comments are not emitted by KoatPrinter, but tolerate
        // a leading-% comment line.
        int pct = line.indexOf('%');
        return pct >= 0 ? line.substring(0, pct) : line;
    }

    /** Parses one {@code src(args) -> tgt(args) [:|: guard]} rule. */
    private static ItsTransition parseRule(String line, List<String> vars,
            Map<String, ItsLocation> locs) {
        String head = line;
        String guardPart = null;
        int gi = line.indexOf(":|:");
        if (gi >= 0) {
            head = line.substring(0, gi);
            guardPart = line.substring(gi + 3);
        }
        int arrow = head.indexOf("->");
        if (arrow < 0) return null;
        String lhs = head.substring(0, arrow).trim();
        String rhs = head.substring(arrow + 2).trim();

        String srcName = functorName(lhs);
        String tgtName = functorName(rhs);
        if (srcName == null || tgtName == null) return null;

        ItsLocation src = location(srcName, vars, locs);
        ItsLocation tgt = location(tgtName, vars, locs);

        List<ItsLinearExpression> updates = new ArrayList<ItsLinearExpression>();
        for (String arg : splitArgs(functorArgs(rhs))) {
            updates.add(parseExpr(arg));
        }

        List<ItsLinearConstraint> guard = new ArrayList<ItsLinearConstraint>();
        if (guardPart != null) {
            for (String c : guardPart.split("&&")) {
                String cc = c.trim();
                if (!cc.isEmpty()) guard.add(parseConstraint(cc));
            }
        }
        return new ItsTransition(src, tgt, guard, updates);
    }

    private static ItsLocation location(String name, List<String> vars,
            Map<String, ItsLocation> locs) {
        ItsLocation l = locs.get(name);
        if (l == null) {
            l = new ItsLocation(name, new ArrayList<String>(vars));
            locs.put(name, l);
        }
        return l;
    }

    /** {@code name(args)} → {@code name}. */
    private static String functorName(String atom) {
        int p = atom.indexOf('(');
        if (p < 0) return atom.trim().isEmpty() ? null : atom.trim();
        return atom.substring(0, p).trim();
    }

    /** {@code name(a, b)} → {@code "a, b"} (empty when no args). */
    private static String functorArgs(String atom) {
        int p = atom.indexOf('(');
        int q = atom.lastIndexOf(')');
        if (p < 0 || q < 0 || q <= p) return "";
        return atom.substring(p + 1, q);
    }

    /** Splits a top-level comma list (our expressions contain no parens/commas). */
    private static List<String> splitArgs(String args) {
        List<String> out = new ArrayList<String>();
        if (args.trim().isEmpty()) return out;
        for (String a : args.split(",")) {
            String t = a.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    /** Parses {@code <lhs> <op> <rhs>} into a {@code (lhs - rhs) OP 0} constraint. */
    static ItsLinearConstraint parseConstraint(String s) {
        ItsLinearConstraint.Op op;
        String opSym;
        if (s.contains(">=")) { op = ItsLinearConstraint.Op.GE; opSym = ">="; }
        else if (s.contains("=")) { op = ItsLinearConstraint.Op.EQ; opSym = "="; }
        else if (s.contains(">")) { op = ItsLinearConstraint.Op.GT; opSym = ">"; }
        else throw new IllegalArgumentException("no comparison operator in constraint: " + s);

        int idx = s.indexOf(opSym);
        String lhs = s.substring(0, idx).trim();
        String rhs = s.substring(idx + opSym.length()).trim();

        ItsLinearExpression le = parseExpr(lhs);
        ItsLinearExpression re = parseExpr(rhs);
        // Combine into (lhs - rhs) OP 0.
        ItsLinearExpression.Builder b = new ItsLinearExpression.Builder();
        b.addConstant(le.constant() - re.constant());
        for (Map.Entry<String, Long> e : le.coefficients().entrySet())
            b.addTerm(e.getKey(), e.getValue());
        for (Map.Entry<String, Long> e : re.coefficients().entrySet())
            b.addTerm(e.getKey(), -e.getValue());
        return new ItsLinearConstraint(b.build(), op);
    }

    /**
     * Parses a linear expression like {@code -LI0 + LO0}, {@code LI2 - LO2 - 1},
     * {@code 2*LI0 + 3}, {@code LO1} or {@code 0} — the {@link
     * ItsLinearExpression#toString()} grammar. Terms are separated by {@code +}/
     * {@code -} (a leading {@code -} is a sign), a term is {@code [coeff*]var} or a
     * bare integer.
     */
    static ItsLinearExpression parseExpr(String expr) {
        ItsLinearExpression.Builder b = new ItsLinearExpression.Builder();
        String s = expr.trim();
        if (s.isEmpty()) return b.build();
        // Normalise separators: " - " becomes " + -", " + " stays, so a split on
        // " + " yields signed tokens; a leading "-term" keeps its sign.
        s = s.replace(" - ", " + -").replace(" + ", " + ");
        for (String tok : s.split(" \\+ ")) {
            String t = tok.trim();
            if (t.isEmpty()) continue;
            long sign = 1;
            while (t.startsWith("-") || t.startsWith("+")) {
                if (t.startsWith("-")) sign = -sign;
                t = t.substring(1).trim();
            }
            if (t.isEmpty()) continue;
            int star = t.indexOf('*');
            if (star >= 0) {
                long coeff = Long.parseLong(t.substring(0, star).trim());
                String var = t.substring(star + 1).trim();
                b.addTerm(var, sign * coeff);
            } else if (isInteger(t)) {
                b.addConstant(sign * Long.parseLong(t));
            } else {
                b.addTerm(t, sign);
            }
        }
        return b.build();
    }

    private static boolean isInteger(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }
}
