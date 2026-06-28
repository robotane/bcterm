package fr.univreunion.bcterm.clp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * The set of methods lying on a cycle of the <em>emission</em> call graph — the
 * CHA dispatch graph the ITS descent edges follow ({@link ClpPlExporter#chaCallees}:
 * a pinned closure body; else every concrete override + escaped-lambda body of a
 * virtual call; else the static resolution). A method is on a call cycle when its
 * SCC has more than one member (mutual recursion) or it calls itself.
 *
 * <p>Interprocedural complement of {@link PolyClpRelationBuilder#blocksOnCycle}:
 * every cycle of the whole-program ITS is either an intraprocedural CFG cycle or
 * passes through a call-graph cycle, so the union of the two is exactly the set
 * of blocks whose continuation-edge precision can influence a ranked SCC. This
 * gates the {@code -Dbcterm.recursiveContSummary} faithful continuation
 * ({@link PolyItsEmitter}); it is a PRECISION gate only — over-approximating the
 * set costs compose time, never soundness, and an unresolved/external callee
 * simply contributes no edge.
 */
final class CallGraphRecursion {

    private CallGraphRecursion() {}

    // One Program per export run; keep the last program's set (identity-keyed memo,
    // same pattern as the resolver caches — an A/B re-export builds a fresh Program).
    private static volatile Program memoProgram;
    private static volatile Set<Method> memoSet;

    /** Whether {@code m} lies on a cycle of {@code program}'s CHA call graph. */
    static boolean onCallCycle(Program program, Method m) {
        Set<Method> s = memoSet;
        if (s == null || memoProgram != program) {
            synchronized (CallGraphRecursion.class) {
                s = memoSet;
                if (s == null || memoProgram != program) {
                    s = compute(program);
                    memoSet = s;
                    memoProgram = program;
                }
            }
        }
        return s.contains(m);
    }

    private static Set<Method> compute(Program program) {
        // succ = supported caller -> supported CHA callees (deterministic order).
        Map<Method, Set<Method>> succ = new LinkedHashMap<Method, Set<Method>>();
        for (Method m : program.getMethods().values()) {
            if (m.isUnsupported() || m.getCfg() == null) continue;
            Set<Method> out = new LinkedHashSet<Method>();
            for (BasicBlock b : m.getCfg().getBlocks()) {
                for (BytecodeInstruction in : b.getInstructions()) {
                    if (!(in instanceof CallInstruction)) continue;
                    for (Method callee : ClpPlExporter.chaCallees(program, (CallInstruction) in)) {
                        if (callee != null && !callee.isUnsupported()) out.add(callee);
                    }
                }
            }
            succ.put(m, out);
        }
        return onCycles(succ);
    }

    /** Members of size-&gt;1 SCCs plus self-callers, by iterative Tarjan. */
    private static Set<Method> onCycles(Map<Method, Set<Method>> succ) {
        Map<Method, Integer> index = new HashMap<Method, Integer>();
        Map<Method, Integer> low = new HashMap<Method, Integer>();
        Deque<Method> stack = new ArrayDeque<Method>();
        Set<Method> onStack = new HashSet<Method>();
        Set<Method> result = new LinkedHashSet<Method>();
        int[] idx = {0};

        for (Method root : succ.keySet()) {
            if (index.containsKey(root)) continue;
            Deque<Frame> work = new ArrayDeque<Frame>();
            index.put(root, idx[0]); low.put(root, idx[0]); idx[0]++;
            stack.push(root); onStack.add(root);
            work.push(new Frame(root, succ.get(root).iterator()));
            while (!work.isEmpty()) {
                Frame fr = work.peek();
                boolean descended = false;
                while (fr.it.hasNext()) {
                    Method w = fr.it.next();
                    if (!succ.containsKey(w)) continue;   // callee without a built node
                    if (!index.containsKey(w)) {
                        index.put(w, idx[0]); low.put(w, idx[0]); idx[0]++;
                        stack.push(w); onStack.add(w);
                        work.push(new Frame(w, succ.get(w).iterator()));
                        descended = true;
                        break;
                    } else if (onStack.contains(w)) {
                        low.put(fr.node, Math.min(low.get(fr.node), index.get(w)));
                    }
                }
                if (descended) continue;
                if (low.get(fr.node).equals(index.get(fr.node))) {
                    // Root of an SCC: pop it; a multi-member SCC is a mutual-recursion
                    // cycle, a singleton is on a cycle only if it calls itself.
                    List<Method> scc = new ArrayList<Method>();
                    Method w;
                    do {
                        w = stack.pop(); onStack.remove(w);
                        scc.add(w);
                    } while (w != fr.node);
                    if (scc.size() > 1) result.addAll(scc);
                    else if (succ.get(fr.node).contains(fr.node)) result.add(fr.node);
                }
                work.pop();
                if (!work.isEmpty()) {
                    Method parent = work.peek().node;
                    low.put(parent, Math.min(low.get(parent), low.get(fr.node)));
                }
            }
        }
        return result;
    }

    private static final class Frame {
        final Method node;
        final Iterator<Method> it;
        Frame(Method node, Iterator<Method> it) { this.node = node; this.it = it; }
    }
}
