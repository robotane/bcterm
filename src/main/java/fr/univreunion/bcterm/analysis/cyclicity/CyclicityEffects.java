package fr.univreunion.bcterm.analysis.cyclicity;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.bytecode.AddInstruction;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Interprocedural "cyclicity effect" summary: for each method, the set of entry
 * parameter slots whose heap structure the method might mutate — hence the only
 * arguments a call to it can turn cyclic.
 *
 * <p>The conservative call rule of {@link BytecodeCyclicityAnalysis} marks
 * <em>every</em> argument of a call as possibly cyclic. That is sound but loses
 * the precision the paper relies on: a method such as
 * {@code List.append(other)} only ever writes freshly allocated nodes, so it
 * cannot make its receiver or {@code other} cyclic, and a caller's acyclic list
 * stays acyclic across the call (Spoto-Mesnard-Payet TOPLAS 2010, Fig 2
 * example). This summary recovers that: only parameters the callee actually
 * writes into are turned cyclic by a call.
 *
 * <p>Soundness rests on a <em>reaches-parameter</em> abstraction: each value is
 * tagged with the set of entry parameters whose structure it may reach. A
 * {@code putfield} on a receiver mutates every parameter the receiver reaches; a
 * call mutates, in the caller, every parameter reaching an argument the callee
 * mutates; and a return value conservatively reaches the union of the call's
 * arguments. A fixpoint over the call graph handles recursion.
 */
public final class CyclicityEffects {

    private CyclicityEffects() {}

    /**
     * @param initLocals number of entry locals (receiver + params) per method
     * @return method name → mutated parameter slots (entry-local indices)
     */
    public static Map<String, Set<Integer>> compute(Program program,
            Map<String, Integer> initLocals) {
        Map<String, Set<Integer>> mutated = new LinkedHashMap<String, Set<Integer>>();
        for (String name : program.getMethodNames()) {
            mutated.put(name, new LinkedHashSet<Integer>());
        }
        boolean changed = true;
        int guard = 0;
        while (changed && guard++ < 64) {
            changed = false;
            for (Method m : program.getMethods().values()) {
                Integer n = initLocals.get(m.getName());
                if (n == null) continue;
                Set<Integer> before = mutated.get(m.getName());
                Set<Integer> after = analyseMethod(m, n.intValue(), program, mutated);
                if (after.size() != before.size() || !before.containsAll(after)) {
                    before.addAll(after);
                    changed = true;
                }
            }
        }
        return mutated;
    }

    /** One intraprocedural pass: the parameters {@code m} mutates given current callee summaries. */
    private static Set<Integer> analyseMethod(Method m, int n, Program program,
            Map<String, Set<Integer>> mutated) {
        CFG cfg = m.getCfg();
        BasicBlock entry = m.getStartBlock();
        if (entry == null) return new LinkedHashSet<Integer>();

        Map<BasicBlock, int[]> frameAt = frames(cfg, entry, n);
        Map<BasicBlock, List<Set<Integer>>> entryState =
                new LinkedHashMap<BasicBlock, List<Set<Integer>>>();
        entryState.put(entry, initialState(n, frameAt.get(entry)));

        Set<Integer> result = new LinkedHashSet<Integer>();
        Deque<BasicBlock> work = new ArrayDeque<BasicBlock>();
        work.add(entry);
        Set<BasicBlock> queued = new HashSet<BasicBlock>();
        queued.add(entry);
        int guard = 0;
        while (!work.isEmpty() && guard++ < 4096) {
            BasicBlock b = work.poll();
            queued.remove(b);
            List<Set<Integer>> in = entryState.get(b);
            if (in == null) continue;
            int[] bf = frameAt.get(b);
            int bLocals = bf == null ? in.size() : bf[0];
            List<Set<Integer>> out = transfer(b, copy(in), bLocals, program, mutated, result);
            for (BasicBlock s : cfg.successorsOf(b)) {
                int[] sf = frameAt.get(s);
                List<Set<Integer>> sIn = stateFor(s, sf, out);
                if (join(entryState, s, sIn)) {
                    if (queued.add(s)) work.add(s);
                }
            }
        }
        return result;
    }

    /** Simulates one block; returns the exit slot-state. Accumulates mutated params into {@code result}. */
    private static List<Set<Integer>> transfer(BasicBlock b, List<Set<Integer>> state,
            int nLocals, Program program, Map<String, Set<Integer>> mutated, Set<Integer> result) {
        Deque<Set<Integer>> stack = new ArrayDeque<Set<Integer>>();
        // state is [locals(0..nLocals-1), stack-bottom..top].
        int split = Math.min(nLocals, state.size());
        List<Set<Integer>> locals = new ArrayList<Set<Integer>>(state.subList(0, split));
        for (int i = split; i < state.size(); i++) stack.addLast(state.get(i));

        for (BytecodeInstruction instr : b.getInstructions()) {
            if (instr instanceof LoadInstruction) {
                int idx = ((LoadInstruction) instr).getIndex();
                stack.addLast(idx < locals.size() ? new LinkedHashSet<Integer>(locals.get(idx))
                        : new LinkedHashSet<Integer>());
            } else if (instr instanceof StoreInstruction) {
                int idx = ((StoreInstruction) instr).getIndex();
                Set<Integer> v = pop(stack);
                while (locals.size() <= idx) locals.add(new LinkedHashSet<Integer>());
                locals.set(idx, v);
            } else if (instr instanceof NewInstruction || instr instanceof ConstInstruction) {
                stack.addLast(new LinkedHashSet<Integer>());
            } else if (instr instanceof DupInstruction) {
                Set<Integer> top = stack.isEmpty() ? new LinkedHashSet<Integer>() : stack.peekLast();
                stack.addLast(new LinkedHashSet<Integer>(top));
            } else if (instr instanceof GetFieldInstruction) {
                Set<Integer> recv = pop(stack);
                stack.addLast(new LinkedHashSet<Integer>(recv)); // field reaches what receiver reaches
            } else if (instr instanceof PutFieldInstruction) {
                Set<Integer> value = pop(stack);
                Set<Integer> recv = pop(stack);
                result.addAll(recv);            // writing into recv mutates every param recv reaches
            } else if (instr instanceof AddInstruction) {
                pop(stack); pop(stack);
                stack.addLast(new LinkedHashSet<Integer>());
            } else if (instr instanceof IncInstruction) {
                // operates on an int local; no reference effect
            } else if (instr instanceof IfEqOfTypeInstruction
                    || instr instanceof IfNeOfTypeInstruction) {
                pop(stack);
            } else if (instr instanceof IfCmpInstruction) {
                pop(stack); pop(stack);
            } else if (instr instanceof CallInstruction) {
                CallInstruction call = (CallInstruction) instr;
                int p = call.getParameterCount();
                List<Set<Integer>> args = new ArrayList<Set<Integer>>();
                for (int i = 0; i <= p; i++) args.add(0, pop(stack));
                Set<Integer> calleeMut = mutated.get(call.getMethodName());
                if (calleeMut != null) {
                    for (int j : calleeMut) if (j < args.size()) result.addAll(args.get(j));
                } else {
                    // unknown callee: conservatively, every argument may be mutated
                    for (Set<Integer> a : args) result.addAll(a);
                }
                if (!"void".equals(call.getReturnType())) {
                    Set<Integer> res = new LinkedHashSet<Integer>(); // return may reach any argument
                    for (Set<Integer> a : args) res.addAll(a);
                    stack.addLast(res);
                }
            }
        }
        List<Set<Integer>> exit = new ArrayList<Set<Integer>>(locals);
        for (Set<Integer> s : stack) exit.add(s);
        return exit;
    }

    // =========================================================================
    // Frame / state plumbing
    // =========================================================================

    private static List<Set<Integer>> initialState(int n, int[] frame) {
        List<Set<Integer>> st = new ArrayList<Set<Integer>>();
        int locals = frame == null ? n : frame[0];
        for (int i = 0; i < locals; i++) {
            Set<Integer> s = new LinkedHashSet<Integer>();
            if (i < n) s.add(Integer.valueOf(i));   // entry param i reaches itself
            st.add(s);
        }
        // entry stack is empty
        return st;
    }

    private static List<Set<Integer>> stateFor(BasicBlock s, int[] frame, List<Set<Integer>> exit) {
        // The successor's entry state = the producer block's exit, re-sized to the
        // successor frame (locals + stack). Reaches-sets carry over by position.
        int locals = frame == null ? exit.size() : frame[0];
        int stack = frame == null ? 0 : frame[1];
        List<Set<Integer>> st = new ArrayList<Set<Integer>>();
        for (int i = 0; i < locals + stack; i++) {
            st.add(i < exit.size() ? new LinkedHashSet<Integer>(exit.get(i)) : new LinkedHashSet<Integer>());
        }
        return st;
    }

    /** Joins (union per slot) {@code in} into {@code entryState[s]}; true if it changed. */
    private static boolean join(Map<BasicBlock, List<Set<Integer>>> entryState,
            BasicBlock s, List<Set<Integer>> in) {
        List<Set<Integer>> cur = entryState.get(s);
        if (cur == null) { entryState.put(s, in); return true; }
        boolean changed = false;
        for (int i = 0; i < Math.min(cur.size(), in.size()); i++) {
            if (cur.get(i).addAll(in.get(i))) changed = true;
        }
        return changed;
    }

    private static List<Set<Integer>> copy(List<Set<Integer>> in) {
        List<Set<Integer>> out = new ArrayList<Set<Integer>>();
        for (Set<Integer> s : in) out.add(new LinkedHashSet<Integer>(s));
        return out;
    }

    private static Set<Integer> pop(Deque<Set<Integer>> stack) {
        return stack.isEmpty() ? new LinkedHashSet<Integer>() : stack.pollLast();
    }

    private static Map<BasicBlock, int[]> frames(CFG cfg, BasicBlock entry, int n) {
        Map<BasicBlock, int[]> frameAt = new LinkedHashMap<BasicBlock, int[]>();
        frameAt.put(entry, new int[]{n, 0});
        Deque<BasicBlock> q = new ArrayDeque<BasicBlock>();
        Set<BasicBlock> seen = new HashSet<BasicBlock>();
        q.add(entry); seen.add(entry);
        while (!q.isEmpty()) {
            BasicBlock b = q.poll();
            int[] f = frameAt.get(b);
            int[] exit = simulate(b.getInstructions(), f[0], f[1]);
            for (BasicBlock s : cfg.successorsOf(b)) {
                if (!frameAt.containsKey(s)) frameAt.put(s, exit);
                if (seen.add(s)) q.add(s);
            }
        }
        return frameAt;
    }

    private static int[] simulate(List<BytecodeInstruction> instrs, int nLocals, int mStack) {
        for (BytecodeInstruction in : instrs) {
            if (in instanceof LoadInstruction || in instanceof NewInstruction
                    || in instanceof ConstInstruction || in instanceof DupInstruction) mStack++;
            else if (in instanceof StoreInstruction) {
                nLocals = Math.max(nLocals, ((StoreInstruction) in).getIndex() + 1);
                mStack = Math.max(0, mStack - 1);
            } else if (in instanceof AddInstruction
                    || in instanceof IfEqOfTypeInstruction || in instanceof IfNeOfTypeInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (in instanceof IfCmpInstruction || in instanceof PutFieldInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (in instanceof IncInstruction) {
                nLocals = Math.max(nLocals, ((IncInstruction) in).getIndex() + 1);
            } else if (in instanceof CallInstruction) {
                CallInstruction c = (CallInstruction) in;
                mStack = Math.max(0, mStack - (c.getParameterCount() + 1));
                if (!"void".equals(c.getReturnType())) mStack++;
            }
        }
        return new int[]{nLocals, mStack};
    }
}
