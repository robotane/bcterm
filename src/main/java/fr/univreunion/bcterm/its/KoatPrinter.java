package fr.univreunion.bcterm.its;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
 *
 * <p>{@link #print(IntegerTransitionSystem, String)} prints only the part of a
 * (whole-program) system reachable from a chosen start functor, so analysing one
 * method does not emit every other method's transitions.
 */
public final class KoatPrinter {

    private KoatPrinter() {}

    /** Prints the whole system, starting from {@link IntegerTransitionSystem#entryLocation()}. */
    public static String print(IntegerTransitionSystem its) {
        return print(its, its.entryLocation());
    }

    /** A synthetic initial location, guaranteed to have no incoming edge (KoAT requires it). */
    private static final String INIT = "koat_init";

    /** Prints the sub-system reachable from {@code startFunctor}. */
    public static String print(IntegerTransitionSystem its, String startFunctor) {
        Set<String> reachable = reachableFrom(its, startFunctor);
        List<String> vars = stateVariables(its, startFunctor);
        String args = String.join(", ", vars);

        // KoAT requires the initial location to have NO incoming transition. The
        // real entry block is often a loop head (it has a back-edge), so we start
        // from a fresh location koat_init whose only rule enters the real start.
        StringBuilder sb = new StringBuilder();
        sb.append("(GOAL COMPLEXITY)\n");
        sb.append("(STARTTERM (FUNCTIONSYMBOLS ").append(INIT).append("))\n");
        sb.append("(VAR ").append(String.join(" ", vars)).append(")\n");
        sb.append("(RULES\n");
        sb.append("  ").append(INIT).append('(').append(args).append(") -> ")
          .append(startFunctor).append('(').append(args).append(")\n");
        for (ItsTransition t : its.transitions()) {
            if (reachable.contains(t.source().name())) sb.append("  ").append(rule(t)).append('\n');
        }
        sb.append(")\n");
        return sb.toString();
    }

    /** Location names reachable from {@code start} by following transitions. */
    private static Set<String> reachableFrom(IntegerTransitionSystem its, String start) {
        // BFS over the source-name adjacency index, O(V+E) instead of the old O(V*E)
        // per-node rescan. The index is built ONCE per ITS and reused across every
        // method's print (see sourceIndex): the whole-jar export prints each method on
        // the same whole-program ITS, so a per-call index would reallocate an E-sized
        // map hundreds of times in the memory-sensitive export phase. The reachable set
        // is unchanged.
        Map<String, List<ItsTransition>> bySource = sourceIndex(its);
        Set<String> seen = new LinkedHashSet<String>();
        Deque<String> q = new ArrayDeque<String>();
        seen.add(start);
        q.add(start);
        while (!q.isEmpty()) {
            String cur = q.poll();
            List<ItsTransition> out = bySource.get(cur);
            if (out == null) continue;
            for (ItsTransition t : out) {
                if (seen.add(t.target().name())) q.add(t.target().name());
            }
        }
        return seen;
    }

    /** A source-name adjacency index together with the transition count it was built from. */
    private static final class SourceIndex {
        final int txnCount;
        final Map<String, List<ItsTransition>> bySource;
        SourceIndex(int txnCount, Map<String, List<ItsTransition>> bySource) {
            this.txnCount = txnCount; this.bySource = bySource;
        }
    }

    /**
     * Per-ITS cache of the source-name → outgoing-transitions index. The whole-program
     * export calls {@link #print} once per method on the <em>same</em> ITS, so building
     * the O(E) index once and reusing it keeps the export allocation-light (the index is
     * otherwise the one new per-call allocation the O(V+E) rewrite introduced). Weakly
     * keyed on the ITS so the index is reclaimed with it (its values reference only
     * transitions/locations, never the ITS, so there is no value→key retention); guarded
     * by the transition count so a mutated ITS rebuilds. Synchronised for the concurrent
     * export — the lookup is cheap next to the BFS it serves.
     */
    private static final Map<IntegerTransitionSystem, SourceIndex> INDEX_CACHE =
            java.util.Collections.synchronizedMap(
                    new java.util.WeakHashMap<IntegerTransitionSystem, SourceIndex>());

    private static Map<String, List<ItsTransition>> sourceIndex(IntegerTransitionSystem its) {
        List<ItsTransition> txns = its.transitions();
        SourceIndex cached = INDEX_CACHE.get(its);
        if (cached != null && cached.txnCount == txns.size()) return cached.bySource;
        Map<String, List<ItsTransition>> bySource = new HashMap<String, List<ItsTransition>>();
        for (ItsTransition t : txns) {
            List<ItsTransition> out = bySource.get(t.source().name());
            if (out == null) { out = new ArrayList<ItsTransition>(); bySource.put(t.source().name(), out); }
            out.add(t);
        }
        INDEX_CACHE.put(its, new SourceIndex(txns.size(), bySource));
        return bySource;
    }

    /** The state variables = the start location's formal args (all locations uniform). */
    private static List<String> stateVariables(IntegerTransitionSystem its, String start) {
        ItsLocation s = its.location(start);
        if (s != null && !s.variables().isEmpty()) return s.variables();
        for (ItsLocation l : its.locations()) {
            if (!l.variables().isEmpty()) return l.variables();
        }
        return java.util.Collections.<String>emptyList();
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
