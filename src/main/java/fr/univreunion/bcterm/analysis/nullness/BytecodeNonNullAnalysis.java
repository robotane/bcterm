package fr.univreunion.bcterm.analysis.nullness;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.bytecode.ArrayLengthInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLoadInstruction;
import fr.univreunion.bcterm.bytecode.ArrayStoreInstruction;
import fr.univreunion.bcterm.bytecode.DivInstruction;
import fr.univreunion.bcterm.bytecode.GetStaticInstruction;
import fr.univreunion.bcterm.bytecode.NewArrayInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueIntOpInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.CatchInstruction;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.StackShuffleInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;

/**
 * A definite-non-null analysis used to prune impossible exception edges
 * (Spoto-Mesnard-Payet TOPLAS 2010 §5: "if null pointer analysis is applied …
 * the catch blocks are removed since the putfield is found to never throw").
 *
 * <p>Forward MUST dataflow: a value is non-null only if it is non-null on every
 * incoming path. A reference produced by {@code new}, by a caught exception, or
 * held in {@code this} is non-null; a field read, a call result, a parameter or
 * {@code aconst_null} is treated as possibly-null. When a {@code getfield} /
 * {@code putfield} / call receiver is definitely non-null it cannot raise a
 * {@code NullPointerException}, so its exceptional edge to the handler is pruned.
 */
public final class BytecodeNonNullAnalysis {

    private BytecodeNonNullAnalysis() {}

    /**
     * Removes exceptional edges (edges into a handler block) whose source block
     * cannot actually throw — i.e. every throwing instruction in it has a
     * definitely-non-null receiver. Mutates {@code cfg}.
     *
     * @param handlers the set of exception-handler blocks (edges into them are the
     *                 exceptional edges built by the importer)
     * @param initLocals number of method-entry locals
     * @param isStatic   whether the method is static (no non-null {@code this})
     */
    public static void pruneCatchEdges(CFG cfg, Set<BasicBlock> handlers,
                                       int initLocals, boolean isStatic) {
        if (handlers.isEmpty()) return;
        List<BasicBlock> blocks = cfg.getBlocks();
        if (blocks.isEmpty()) return;

        int nLocals = maxLocals(blocks, initLocals);

        // Fixpoint over block-entry states (intersection join).
        Map<BasicBlock, boolean[]> entryLocals = new LinkedHashMap<BasicBlock, boolean[]>();
        Map<BasicBlock, boolean[]> entryStack = new LinkedHashMap<BasicBlock, boolean[]>();
        BasicBlock start = blocks.get(0);
        boolean[] startLocals = new boolean[nLocals];
        if (!isStatic && nLocals > 0) startLocals[0] = true;   // `this` is non-null
        entryLocals.put(start, startLocals);
        entryStack.put(start, new boolean[0]);

        boolean changed;
        int guard = 0;
        do {
            changed = false;
            guard++;
            for (BasicBlock block : blocks) {
                boolean[] locIn = entryLocals.get(block);
                boolean[] stkIn = entryStack.get(block);
                if (locIn == null) continue;
                State out = run(block, locIn, stkIn, nLocals, null);
                for (BasicBlock succ : cfg.successorsOf(block)) {
                    if (join(entryLocals, entryStack, succ, out.locals, out.stack)) changed = true;
                }
            }
        } while (changed && guard < 64);

        // Prune: an edge B -> H (H a handler) is removed iff B cannot throw.
        for (BasicBlock h : handlers) {
            for (BasicBlock b : new ArrayList<BasicBlock>(cfg.getBlocks())) {
                if (b == h) continue;
                Set<BasicBlock> succ = cfg.successorsOf(b);
                if (!succ.contains(h)) continue;
                boolean[] locIn = entryLocals.get(b);
                if (locIn == null) continue;   // unreachable source: leave as-is

                // Only prune a block that can also proceed NORMALLY (has a
                // non-handler successor). A block whose only successors are handlers
                // has no normal continuation — it always throws (e.g. `athrow`), so
                // its catch edge must never be pruned (that would lose the throw).
                boolean hasNormalSucc = false;
                for (BasicBlock s : succ) {
                    if (!handlers.contains(s)) { hasNormalSucc = true; break; }
                }
                if (!hasNormalSucc) continue;

                if (!canThrow(b, locIn, entryStack.get(b), nLocals)) {
                    cfg.removeEdge(b, h);
                }
            }
        }
    }

    /** True iff some throwing instruction in {@code block} has a possibly-null receiver. */
    private static boolean canThrow(BasicBlock block, boolean[] locIn, boolean[] stkIn, int nLocals) {
        boolean[] flag = {false};
        run(block, locIn, stkIn, nLocals, flag);
        return flag[0];
    }

    /** Simulated non-null state after a block. */
    private static final class State {
        final boolean[] locals;
        final boolean[] stack;
        State(boolean[] locals, boolean[] stack) { this.locals = locals; this.stack = stack; }
    }

    /**
     * Runs the non-null transfer over a block's instructions. If {@code throwFlag}
     * is non-null, sets {@code throwFlag[0]=true} when a throwing instruction has a
     * possibly-null receiver.
     */
    private static State run(BasicBlock block, boolean[] locIn, boolean[] stkIn,
                             int nLocals, boolean[] throwFlag) {
        boolean[] locals = Arrays.copyOf(locIn, nLocals);
        Deque<Boolean> stack = new ArrayDeque<Boolean>();
        for (boolean v : stkIn) stack.addLast(Boolean.valueOf(v));

        for (BytecodeInstruction in : block.getInstructions()) {
            if (in instanceof CatchInstruction) {
                stack.clear();
                stack.addLast(Boolean.TRUE);            // caught exception is non-null
            } else if (in instanceof NewInstruction) {
                stack.addLast(Boolean.TRUE);
            } else if (in instanceof LoadInstruction) {
                int i = ((LoadInstruction) in).getIndex();
                stack.addLast(Boolean.valueOf(i >= 0 && i < nLocals && locals[i]));
            } else if (in instanceof StoreInstruction) {
                int i = ((StoreInstruction) in).getIndex();
                boolean v = pop(stack);
                if (i >= 0 && i < nLocals) locals[i] = v;
            } else if (in instanceof DupInstruction) {
                stack.addLast(Boolean.valueOf(!stack.isEmpty() && stack.peekLast()));
            } else if (in instanceof NegInstruction) {
                if (!stack.isEmpty()) stack.pollLast();
                stack.addLast(Boolean.FALSE);           // an int — not a known non-null ref
            } else if (in instanceof StackShuffleInstruction) {
                StackShuffleInstruction.apply(((StackShuffleInstruction) in).getKind(),
                        stack, () -> Boolean.FALSE);
            } else if (in instanceof ConstInstruction) {
                stack.addLast(Boolean.FALSE);           // null or int — not a known non-null ref
            } else if (in instanceof GetFieldInstruction) {
                boolean recv = pop(stack);              // receiver = top
                if (throwFlag != null && !recv) throwFlag[0] = true;
                stack.addLast(Boolean.FALSE);           // field value may be null
            } else if (in instanceof PutFieldInstruction) {
                boolean value = pop(stack);             // value (top)
                boolean recv = pop(stack);              // receiver (below)
                if (throwFlag != null && !recv) throwFlag[0] = true;
            } else if (in instanceof CallInstruction) {
                CallInstruction c = (CallInstruction) in;
                int np = c.getParameterCount();
                boolean[] args = new boolean[np];
                for (int k = np - 1; k >= 0; k--) args[k] = pop(stack);
                if (!c.isStatic()) {
                    boolean recv = pop(stack);          // receiver below the args
                    if (throwFlag != null && !recv) throwFlag[0] = true;   // NPE on null receiver
                }
                if (!"void".equals(c.getReturnType())) stack.addLast(Boolean.FALSE);
            } else if (in instanceof IncInstruction) {
                // no stack effect
            } else if (in instanceof IfEqOfTypeInstruction || in instanceof IfNeOfTypeInstruction) {
                pop(stack);
            } else if (in instanceof IfCmpInstruction) {
                pop(stack); pop(stack);
            } else if (in instanceof PopInstruction) {
                for (int k = 0; k < ((PopInstruction) in).getCount(); k++) pop(stack);
            } else if (in instanceof ArrayLengthInstruction) {
                boolean recv = pop(stack);              // array ref
                if (throwFlag != null && !recv) throwFlag[0] = true;   // NPE on null array
                stack.addLast(Boolean.FALSE);           // length is an int
            } else if (in instanceof NewArrayInstruction) {
                for (int k = 0; k < ((NewArrayInstruction) in).getDimensions(); k++) pop(stack);
                // A negative dimension raises NegativeArraySizeException — not an NPE,
                // so null analysis cannot rule it out: the catch edge must survive.
                if (throwFlag != null) throwFlag[0] = true;
                stack.addLast(Boolean.TRUE);            // fresh array is non-null
            } else if (in instanceof ArrayLoadInstruction) {
                pop(stack);                             // index
                boolean recv = pop(stack);              // array ref
                if (throwFlag != null && !recv) throwFlag[0] = true;
                stack.addLast(Boolean.FALSE);           // element may be null
            } else if (in instanceof ArrayStoreInstruction) {
                pop(stack);                             // value
                pop(stack);                             // index
                boolean recv = pop(stack);              // array ref
                if (throwFlag != null && !recv) throwFlag[0] = true;
            } else if (in instanceof GetStaticInstruction) {
                stack.addLast(Boolean.FALSE);           // static value may be null
            } else if (in instanceof PutStaticInstruction) {
                pop(stack);
            } else if (in instanceof DivInstruction) {
                // idiv / ldiv: a zero divisor raises ArithmeticException — not an NPE,
                // so null analysis cannot prune the catch edge. (Float/double division
                // is modelled as an OpaqueIntOp and never throws.)
                pop(stack); pop(stack);
                if (throwFlag != null) throwFlag[0] = true;
                stack.addLast(Boolean.FALSE);
            } else if (in instanceof OpaqueIntOpInstruction) {
                // irem / lrem ("rem") raise ArithmeticException on a zero divisor;
                // the other opaque ops (ushr/and/or/xor/cmp/fp) never throw.
                pop(stack); pop(stack);
                if (throwFlag != null && "rem".equals(in.toString())) throwFlag[0] = true;
                stack.addLast(Boolean.FALSE);
            } else {
                // add/sub/mul/shl/shr: pop two ints, push one (not non-null)
                pop(stack); pop(stack);
                stack.addLast(Boolean.FALSE);
            }
        }
        boolean[] stk = new boolean[stack.size()];
        int j = 0;
        for (Boolean v : stack) stk[j++] = v.booleanValue();
        return new State(locals, stk);
    }

    private static boolean pop(Deque<Boolean> stack) {
        Boolean v = stack.pollLast();
        return v != null && v.booleanValue();
    }

    /** Intersection join into {@code succ}'s entry; returns true if it changed. */
    private static boolean join(Map<BasicBlock, boolean[]> entryLocals,
                                Map<BasicBlock, boolean[]> entryStack,
                                BasicBlock succ, boolean[] locals, boolean[] stack) {
        boolean[] prevL = entryLocals.get(succ);
        boolean[] prevS = entryStack.get(succ);
        if (prevL == null) {
            entryLocals.put(succ, Arrays.copyOf(locals, locals.length));
            entryStack.put(succ, Arrays.copyOf(stack, stack.length));
            return true;
        }
        boolean changed = false;
        for (int i = 0; i < prevL.length && i < locals.length; i++) {
            boolean nv = prevL[i] && locals[i];
            if (nv != prevL[i]) { prevL[i] = nv; changed = true; }
        }
        // Stacks at a join have equal depth (the frame is consistent); guard anyway.
        int d = Math.min(prevS.length, stack.length);
        for (int i = 0; i < d; i++) {
            boolean nv = prevS[i] && stack[i];
            if (nv != prevS[i]) { prevS[i] = nv; changed = true; }
        }
        return changed;
    }

    private static int maxLocals(List<BasicBlock> blocks, int initLocals) {
        int max = initLocals;
        for (BasicBlock b : blocks) {
            for (BytecodeInstruction in : b.getInstructions()) {
                if (in instanceof StoreInstruction) max = Math.max(max, ((StoreInstruction) in).getIndex() + 1);
                else if (in instanceof LoadInstruction) max = Math.max(max, ((LoadInstruction) in).getIndex() + 1);
                else if (in instanceof IncInstruction) max = Math.max(max, ((IncInstruction) in).getIndex() + 1);
            }
        }
        return max;
    }
}
