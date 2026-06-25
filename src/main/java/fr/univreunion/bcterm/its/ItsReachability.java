package fr.univreunion.bcterm.its;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Control-flow reachability over the whole-program {@link IntegerTransitionSystem}.
 *
 * <p>The single inter-procedural ITS already contains every edge that can carry an
 * infinite run: a loop back-edge, a call edge into a callee's entry location
 * (clause 5) and a divergent-call edge (clause 6). A method therefore terminates
 * <em>trivially</em> — no ranking function, no LP, no RaTI spawn — exactly when the
 * subgraph reachable from its entry location is acyclic: a finite DAG of transitions
 * has no infinite run whatever the heap. This is the sound direction (the ITS
 * over-approximates the program), and using the COMPLETE graph (not a method's local
 * CFG) is what makes it sound across call/divergent edges: {@code Diff.main} has no
 * loop of its own but a divergent edge into {@code dif}, so its reachable subgraph is
 * cyclic and it is NOT skipped.
 *
 * <p>Soundness guard: an {@link ItsTransition#isSupported() unsupported} transition is
 * a modelling gap — the step could itself hide a loop — so its source is treated as if
 * it reached a cycle. A method whose reachable subgraph contains an unsupported
 * transition is never declared trivially terminating.
 */
public final class ItsReachability {

    private ItsReachability() {}

    /**
     * Location names from which a control cycle (or an unsupported transition) is
     * reachable. A method's entry being absent from this set proves the method
     * terminates trivially.
     */
    public static Set<String> locationsReachingCycle(IntegerTransitionSystem its) {
        // Index nodes and build the forward adjacency (by location name).
        Map<String, List<String>> succ = new HashMap<String, List<String>>();
        Map<String, List<String>> pred = new HashMap<String, List<String>>();
        for (ItsLocation l : its.locations()) {
            succ.put(l.name(), new ArrayList<String>());
            pred.put(l.name(), new ArrayList<String>());
        }
        // Seed: nodes that are themselves on/at a cycle-bearing or unmodelled step.
        Set<String> seed = new HashSet<String>();
        for (ItsTransition t : its.transitions()) {
            String s = t.source().name();
            String d = t.target().name();
            succ.computeIfAbsent(s, k -> new ArrayList<String>()).add(d);
            pred.computeIfAbsent(d, k -> new ArrayList<String>()).add(s);
            if (s.equals(d)) seed.add(s);            // self-loop
            if (!t.isSupported()) seed.add(s);        // modelling gap — be conservative
        }

        // SCC decomposition (iterative Tarjan) — a node in an SCC of size > 1 lies on
        // a cycle. Self-loops are already seeded above.
        markNonTrivialSccs(succ, seed);

        // Reverse-reachability: everything that can reach a seeded node also reaches a
        // cycle. BFS backward over the predecessor graph from the seed set.
        Set<String> reaches = new HashSet<String>(seed);
        Deque<String> work = new ArrayDeque<String>(seed);
        while (!work.isEmpty()) {
            String n = work.poll();
            List<String> ps = pred.get(n);
            if (ps == null) continue;
            for (String p : ps) {
                if (reaches.add(p)) work.add(p);
            }
        }
        return reaches;
    }

    /**
     * Location names that lie ON a control cycle (a self-loop, a node of a non-trivial
     * SCC) or carry an unsupported step. Distinct from {@link #locationsReachingCycle}:
     * that set is the reverse-reachability closure of THIS one. Used by the termination
     * report to attribute a possibly-diverging method to its OWN loop (one of its
     * locations is on a cycle) versus an inherited one (it only reaches a callee's cycle).
     */
    public static Set<String> locationsOnCycle(IntegerTransitionSystem its) {
        Map<String, List<String>> succ = new HashMap<String, List<String>>();
        for (ItsLocation l : its.locations()) succ.put(l.name(), new ArrayList<String>());
        Set<String> seed = new HashSet<String>();
        for (ItsTransition t : its.transitions()) {
            String s = t.source().name();
            String d = t.target().name();
            succ.computeIfAbsent(s, k -> new ArrayList<String>()).add(d);
            if (s.equals(d)) seed.add(s);
            if (!t.isSupported()) seed.add(s);
        }
        markNonTrivialSccs(succ, seed);
        return seed;
    }

    /**
     * Location names FORWARD-reachable from a location that lies on a control cycle
     * (the {@link #locationsOnCycle} set), the on-cycle nodes included. A method whose
     * body is reachable from a caller's loop appears here: its fragment is traversed by
     * that caller's ranking proof, so it cannot be pruned without weakening the caller.
     * Complements {@link #locationsReachingCycle} (backward closure): together they
     * bound the "truly dead" locations — reachable from no cycle AND reaching no cycle.
     */
    public static Set<String> locationsReachableFromCycle(IntegerTransitionSystem its) {
        Map<String, List<String>> succ = new HashMap<String, List<String>>();
        for (ItsLocation l : its.locations()) succ.put(l.name(), new ArrayList<String>());
        Set<String> onCycle = new HashSet<String>();
        for (ItsTransition t : its.transitions()) {
            String s = t.source().name();
            String d = t.target().name();
            succ.computeIfAbsent(s, k -> new ArrayList<String>()).add(d);
            if (s.equals(d)) onCycle.add(s);
            if (!t.isSupported()) onCycle.add(s);
        }
        markNonTrivialSccs(succ, onCycle);
        Set<String> reachable = new HashSet<String>(onCycle);
        Deque<String> work = new ArrayDeque<String>(onCycle);
        while (!work.isEmpty()) {
            String n = work.poll();
            List<String> ss = succ.get(n);
            if (ss == null) continue;
            for (String d : ss) if (reachable.add(d)) work.add(d);
        }
        return reachable;
    }

    /** Add to {@code seed} every node that belongs to a strongly connected component
     * of size &gt; 1 (i.e. lies on a multi-node control cycle). */
    private static void markNonTrivialSccs(Map<String, List<String>> succ, Set<String> seed) {
        Map<String, Integer> index = new HashMap<String, Integer>();
        Map<String, Integer> low = new HashMap<String, Integer>();
        Set<String> onStack = new HashSet<String>();
        Deque<String> stack = new ArrayDeque<String>();
        int[] counter = {0};

        for (String root : succ.keySet()) {
            if (index.containsKey(root)) continue;
            // Iterative DFS frame: (node, next-successor-cursor).
            Deque<String> dfsNode = new ArrayDeque<String>();
            Deque<Integer> dfsIdx = new ArrayDeque<Integer>();
            dfsNode.push(root);
            dfsIdx.push(0);
            index.put(root, counter[0]);
            low.put(root, counter[0]);
            counter[0]++;
            stack.push(root);
            onStack.add(root);

            while (!dfsNode.isEmpty()) {
                String v = dfsNode.peek();
                int i = dfsIdx.pop();
                List<String> outs = succ.get(v);
                boolean descended = false;
                while (outs != null && i < outs.size()) {
                    String w = outs.get(i);
                    i++;
                    if (!index.containsKey(w)) {
                        dfsIdx.push(i);            // resume v here after w returns
                        dfsNode.push(w);
                        dfsIdx.push(0);
                        index.put(w, counter[0]);
                        low.put(w, counter[0]);
                        counter[0]++;
                        stack.push(w);
                        onStack.add(w);
                        descended = true;
                        break;
                    } else if (onStack.contains(w)) {
                        low.put(v, Math.min(low.get(v), index.get(w)));
                    }
                }
                if (descended) continue;
                // v fully explored: close its SCC if it is a root.
                if (low.get(v).equals(index.get(v))) {
                    List<String> comp = new ArrayList<String>();
                    String w;
                    do {
                        w = stack.pop();
                        onStack.remove(w);
                        comp.add(w);
                    } while (!w.equals(v));
                    if (comp.size() > 1) seed.addAll(comp);
                }
                dfsNode.pop();
                if (!dfsNode.isEmpty()) {
                    String parent = dfsNode.peek();
                    low.put(parent, Math.min(low.get(parent), low.get(v)));
                }
            }
        }
    }
}
