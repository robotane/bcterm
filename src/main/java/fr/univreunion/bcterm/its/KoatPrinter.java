package fr.univreunion.bcterm.its;

import java.util.List;

/**
 * Prints an {@link IntegerTransitionSystem} in the KoAT / KITTeL integer
 * transition-system format. This single format is dual-use: it is the input
 * format of <b>iRankFinder</b> (for ranking-function termination proofs) and of
 * <b>KoAT</b> (for complexity bounds), both read by genericparser.
 *
 * <p>Output shape:
 * <pre>
 * (GOAL COMPLEXITY)
 * (STARTTERM (FUNCTIONSYMBOLS &lt;entry&gt;))
 * (VAR LI0 LI1 SI0 ...)
 * (RULES
 *   src(LI0,LI1,SI0) -&gt; tgt(LO0,LO1,SO0) :|: LI0 - LO0 - 1 = 0 &amp;&amp; LI1 &gt;= 0
 *   ...
 * )
 * </pre>
 *
 * <p>The state variables (VAR) are the locations' formal arguments
 * {@code LI*,SI*}; a transition's {@link ItsTransition#updates() updates} pass the
 * block's output variables {@code LO*,SO*} as the next state, and the guard
 * relates the two. The update variables are fresh (not declared in VAR), which
 * the parser treats as nondeterministic — exactly the relational step a
 * path-length relation needs (an output may be bounded, not determined).
 */
public final class KoatPrinter {

    private KoatPrinter() {}

    public static String print(IntegerTransitionSystem its) {
        StringBuilder sb = new StringBuilder();
        sb.append("(GOAL COMPLEXITY)\n");
        sb.append("(STARTTERM (FUNCTIONSYMBOLS ").append(its.entryLocation()).append("))\n");
        sb.append("(VAR ").append(String.join(" ", stateVariables(its))).append(")\n");
        sb.append("(RULES\n");
        for (ItsTransition t : its.transitions()) {
            sb.append("  ").append(rule(t)).append('\n');
        }
        sb.append(")\n");
        return sb.toString();
    }

    /** The state variables = the entry location's formal args (all locations uniform). */
    private static List<String> stateVariables(IntegerTransitionSystem its) {
        ItsLocation entry = its.location(its.entryLocation());
        if (entry == null || entry.variables().isEmpty()) {
            for (ItsLocation l : its.locations()) {
                if (!l.variables().isEmpty()) return l.variables();
            }
        }
        return entry != null ? entry.variables() : java.util.Collections.<String>emptyList();
    }

    private static String rule(ItsTransition t) {
        StringBuilder sb = new StringBuilder();
        sb.append(t.source().name()).append('(')
          .append(String.join(", ", t.source().variables())).append(')');
        sb.append(" -> ").append(t.target().name()).append('(');
        List<ItsLinearExpression> u = t.updates();
        for (int i = 0; i < u.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(u.get(i));
        }
        sb.append(')');
        List<ItsLinearConstraint> g = t.constraints();
        if (!g.isEmpty()) {
            sb.append(" :|: ");
            for (int i = 0; i < g.size(); i++) {
                if (i > 0) sb.append(" && ");
                sb.append(g.get(i));
            }
        }
        return sb.toString();
    }
}
