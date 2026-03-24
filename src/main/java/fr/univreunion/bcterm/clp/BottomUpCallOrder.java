package fr.univreunion.bcterm.clp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.its.ItsTransition;

/**
 * Bottom-up call-graph order for the relational-summary proof cut
 * ({@code -Dbcterm.bottomUpSummary}).
 *
 * <p>The whole-program ITS inlines each callee's body at its call sites (a call edge to the
 * callee's entry, plus the callee's own transitions, in the call-site context — cTI clause
 * #5). Proving a method therefore re-traverses the transitive call graph, so the per-method
 * reachable set spans the program (measured mean 447 locations on Kitten) and the invariant
 * fixpoint / SCC ranking is redone once per caller — an O(methods × program) redundancy.
 *
 * <p>TOPLAS2010 §7.3 (Julia) instead computes a per-method input→output <em>relation</em>
 * once, bottom-up over the call-graph SCCs, and reuses it at every call site. BCTerm already
 * carries that relation (the {@link ReturnSummaries} summary applied on the call's
 * continuation edge, Def 51); the only thing the inlined body adds is the clause-(6)
 * divergence path. So once a callee is proved <em>unconditionally</em> terminating, its body
 * is redundant for proving any caller and may be cut (its divergent path is infeasible —
 * exactly cTI's clause-(6) drop, applied comprehensively rather than only at composed-eligible
 * sites). Processing methods in bottom-up order makes every callee's verdict known before its
 * callers, so the cut set grows monotonically as the verdict loop descends to the entry points.
 *
 * <p>This class derives, from the export's authoritative location→method map:
 * <ul>
 *   <li>{@link #order()} — method presentation names in bottom-up order (callees before
 *       callers; mutually recursive methods, one SCC, are adjacent in arbitrary internal
 *       order). Tarjan emits an SCC only after every SCC it calls is emitted, so its emission
 *       order is already bottom-up.</li>
 *   <li>{@link #entryFunctors(String)} — the entry functors (call-edge targets, all contexts)
 *       of a method, to add to the cut set once that method is proved terminating.</li>
 * </ul>
 */
public final class BottomUpCallOrder {

    private final List<String> order;
    private final Map<String, Set<String>> entryFunctorsByMethod;

    private BottomUpCallOrder(List<String> order, Map<String, Set<String>> entries) {
        this.order = order;
        this.entryFunctorsByMethod = entries;
    }

    /** Method presentation names in bottom-up (callees-first) order. */
    public List<String> order() { return order; }

    /** The entry functors (all contexts) of {@code method}; empty if none observed. */
    public Set<String> entryFunctors(String method) {
        Set<String> s = entryFunctorsByMethod.get(method);
        return s == null ? java.util.Collections.<String>emptySet() : s;
    }

    /**
     * Builds the order from a whole-program export. {@code methodByLocation} maps every
     * location functor to its owning method ({@code presentationName()}); a transition whose
     * endpoints belong to different methods is a call edge (caller → callee), and its target
     * is one of the callee's entry functors.
     */
    public static BottomUpCallOrder from(fr.univreunion.bcterm.its.IntegerTransitionSystem its,
            Map<String, String> methodByLocation) {
        // Call graph: caller method -> set of callee methods. Nodes = all owning methods.
        Map<String, Set<String>> succ = new HashMap<String, Set<String>>();
        Map<String, Set<String>> entries = new HashMap<String, Set<String>>();
        Set<String> nodes = new LinkedHashSet<String>(methodByLocation.values());
        for (String m : nodes) succ.put(m, new LinkedHashSet<String>());

        for (ItsTransition t : its.transitions()) {
            String caller = methodByLocation.get(t.source().name());
            String callee = methodByLocation.get(t.target().name());
            if (caller == null || callee == null || caller.equals(callee)) continue;
            succ.get(caller).add(callee);
            entries.computeIfAbsent(callee, k -> new LinkedHashSet<String>()).add(t.target().name());
        }

        List<String> emitted = tarjanBottomUp(nodes, succ);
        return new BottomUpCallOrder(emitted, entries);
    }

    /**
     * Iterative Tarjan SCC. Returns nodes in SCC-completion order, which for a caller→callee
     * graph is bottom-up (a method is emitted only after all the methods it calls). Within one
     * strongly-connected component (mutual recursion) the internal order is unspecified.
     */
    private static List<String> tarjanBottomUp(Set<String> nodes, Map<String, Set<String>> succ) {
        Map<String, Integer> index = new HashMap<String, Integer>();
        Map<String, Integer> low = new HashMap<String, Integer>();
        Deque<String> stack = new ArrayDeque<String>();
        Set<String> onStack = new HashSet<String>();
        List<String> out = new ArrayList<String>(nodes.size());
        int[] idx = {0};

        // Explicit work stack of (node, successor-iterator) frames.
        for (String root : nodes) {
            if (index.containsKey(root)) continue;
            Deque<Frame> work = new ArrayDeque<Frame>();
            work.push(new Frame(root, succ.getOrDefault(root, java.util.Collections.<String>emptySet()).iterator()));
            index.put(root, idx[0]); low.put(root, idx[0]); idx[0]++;
            stack.push(root); onStack.add(root);
            while (!work.isEmpty()) {
                Frame fr = work.peek();
                boolean descended = false;
                while (fr.it.hasNext()) {
                    String w = fr.it.next();
                    if (!index.containsKey(w)) {
                        index.put(w, idx[0]); low.put(w, idx[0]); idx[0]++;
                        stack.push(w); onStack.add(w);
                        work.push(new Frame(w, succ.getOrDefault(w, java.util.Collections.<String>emptySet()).iterator()));
                        descended = true;
                        break;
                    } else if (onStack.contains(w)) {
                        low.put(fr.node, Math.min(low.get(fr.node), index.get(w)));
                    }
                }
                if (descended) continue;
                // fr is fully explored: finish it.
                if (low.get(fr.node).equals(index.get(fr.node))) {
                    // Root of an SCC: pop it. Emission here is bottom-up.
                    String w;
                    do {
                        w = stack.pop(); onStack.remove(w);
                        out.add(w);
                    } while (!w.equals(fr.node));
                }
                work.pop();
                if (!work.isEmpty()) {
                    String parent = work.peek().node;
                    low.put(parent, Math.min(low.get(parent), low.get(fr.node)));
                }
            }
        }
        return out;
    }

    private static final class Frame {
        final String node;
        final java.util.Iterator<String> it;
        Frame(String node, java.util.Iterator<String> it) { this.node = node; this.it = it; }
    }
}
