package fr.univreunion.bcterm.analysis.cyclicity;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.sharing.Sh;
import fr.univreunion.bcterm.bytecode.AddInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLengthInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLoadInstruction;
import fr.univreunion.bcterm.bytecode.ArrayStoreInstruction;
import fr.univreunion.bcterm.bytecode.GetStaticInstruction;
import fr.univreunion.bcterm.bytecode.NewArrayInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
import fr.univreunion.bcterm.bytecode.SubInstruction;
import fr.univreunion.bcterm.bytecode.MulInstruction;
import fr.univreunion.bcterm.bytecode.DivInstruction;
import fr.univreunion.bcterm.bytecode.ShlInstruction;
import fr.univreunion.bcterm.bytecode.ShrInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueIntOpInstruction;
import fr.univreunion.bcterm.bytecode.CatchInstruction;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueUnaryInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.StackShuffleInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.analysis.Fixpoints;
import fr.univreunion.bcterm.program.Method;

/**
 * Intraprocedural bytecode non-cyclicity analysis.
 *
 * <p>This is the §4.3 cyclicity information required by the TOPLAS CLP(PL)
 * compiler: for every bytecode instruction it exposes the NC state just before
 * and just after the instruction.  Names follow the paper convention:
 * {@code l<i>} for locals, {@code s<i>} for stack entries, and {@code t<i>}
 * for temporaries introduced during abstract execution.
 *
 * <p>Reference inputs are not assumed non-cyclic globally.  Callers may pass a
 * context containing only the input local indexes proven non-cyclic at a
 * concrete call site.  Non-cyclical static types, such as primitives and
 * arrays, are always inserted in the initial NC state.
 */
public final class BytecodeCyclicityAnalysis {

    private BytecodeCyclicityAnalysis() {}

    public static Result analyze(Method method, int initLocals) {
        return analyze(method, initLocals, Collections.<Integer>emptySet());
    }

    public static Result analyze(Method method, int initLocals,
                                 Set<Integer> nonCyclicInputs) {
        return analyze(method, initLocals, nonCyclicInputs,
                BytecodeSharingAnalysis.analyze(method, initLocals));
    }

    public static Result analyze(Method method, int initLocals,
                                 Set<Integer> nonCyclicInputs,
                                 BytecodeSharingAnalysis.Result sharing) {
        return analyze(method, initLocals, nonCyclicInputs, sharing, null);
    }

    /**
     * @param summary interprocedural cyclicity effect summary
     *        ({@link CyclicityEffects}): which parameters each callee may turn
     *        cyclic and which parameters its return value reaches. When
     *        {@code null}, a call conservatively makes every argument cyclic and
     *        leaves its return value cyclic.
     */
    public static Result analyze(Method method, int initLocals,
                                 Set<Integer> nonCyclicInputs,
                                 BytecodeSharingAnalysis.Result sharing,
                                 CyclicityEffects.Summary summary) {
        CFG cfg = method.getCfg();
        List<BasicBlock> blocks = cfg.getBlocks();
        if (blocks.isEmpty()) return Result.empty();

        Map<BasicBlock, int[]> frameAt = computeFrames(cfg, blocks.get(0), initLocals);
        Map<BasicBlock, NC> entry = new LinkedHashMap<BasicBlock, NC>();
        BasicBlock start = blocks.get(0);
        entry.put(start, initialState(method, initLocals, nonCyclicInputs));

        boolean changed;
        int guard = 0;
        int cap = Fixpoints.cap(blocks.size());
        do {
            changed = false;
            guard++;
            for (BasicBlock block : blocks) {
                NC in = entry.get(block);
                int[] frame = frameAt.get(block);
                if (in == null || frame == null) continue;

                Transfer out = transfer(block, block.getInstructions(), frame[0], frame[1],
                        in, sharing, summary, null, null);
                for (BasicBlock succ : cfg.successorsOf(block)) {
                    int[] succFrame = frameAt.get(succ);
                    if (succFrame == null) continue;
                    NC candidate = remap(out, succFrame[0], succFrame[1]);
                    NC previous = entry.get(succ);
                    NC joined = previous == null ? candidate : previous.intersect(candidate);
                    if (!joined.equals(previous)) {
                        entry.put(succ, joined);
                        changed = true;
                    }
                }
            }
        } while (changed && guard < cap);
        if (changed) throw Fixpoints.diverged(method, "cyclicity", cap);

        Map<BasicBlock, List<NC>> before = new LinkedHashMap<BasicBlock, List<NC>>();
        Map<BasicBlock, List<NC>> after = new LinkedHashMap<BasicBlock, List<NC>>();
        Map<BasicBlock, List<List<String>>> stackBefore =
                new LinkedHashMap<BasicBlock, List<List<String>>>();
        for (BasicBlock block : blocks) {
            NC in = entry.get(block);
            int[] frame = frameAt.get(block);
            if (in == null || frame == null) continue;
            List<NC> states = new ArrayList<NC>();
            List<NC> afterStates = new ArrayList<NC>();
            List<List<String>> stacks = new ArrayList<List<String>>();
            transfer(block, block.getInstructions(), frame[0], frame[1],
                    in, sharing, summary, states, afterStates, stacks);
            before.put(block, Collections.unmodifiableList(states));
            after.put(block, Collections.unmodifiableList(afterStates));
            stackBefore.put(block, Collections.unmodifiableList(stacks));
        }
        return new Result(entry, before, after, stackBefore);
    }

    private static Map<BasicBlock, int[]> computeFrames(CFG cfg, BasicBlock entry, int initLocals) {
        Map<BasicBlock, int[]> frameAt = new LinkedHashMap<BasicBlock, int[]>();
        frameAt.put(entry, new int[]{initLocals, 0});

        Deque<BasicBlock> queue = new ArrayDeque<BasicBlock>();
        queue.add(entry);

        while (!queue.isEmpty()) {
            BasicBlock block = queue.poll();
            int[] frame = frameAt.get(block);
            int[] exit = simulateCounts(block.getInstructions(), frame[0], frame[1]);
            for (BasicBlock succ : cfg.successorsOf(block)) {
                if (!frameAt.containsKey(succ)) {
                    frameAt.put(succ, new int[]{exit[0], exit[1]});
                    queue.add(succ);
                }
            }
        }
        return frameAt;
    }

    private static NC initialState(Method method, int initLocals,
                                   Set<Integer> nonCyclicInputs) {
        Set<String> nc = new LinkedHashSet<String>();
        List<String> types = initialLocalTypes(method, initLocals);
        for (int i = 0; i < initLocals; i++) {
            String v = "l" + i;
            String type = i < types.size() ? types.get(i) : null;
            if (isNonCyclicalType(type) || nonCyclicInputs.contains(Integer.valueOf(i))) {
                nc.add(v);
            }
        }
        return NC.of(nc);
    }

    private static List<String> initialLocalTypes(Method method, int initLocals) {
        List<String> types = new ArrayList<String>();
        boolean isStatic = method.getName().startsWith("main");
        if (!isStatic) types.add(null);

        String sig = method.getSignature();
        int open = sig == null ? -1 : sig.indexOf('(');
        int close = sig == null ? -1 : sig.indexOf(')');
        if (open >= 0 && close > open + 1) {
            String params = sig.substring(open + 1, close).trim();
            if (!params.isEmpty()) {
                for (String p : params.split(",")) types.add(p.trim());
            }
        }
        while (types.size() < initLocals) types.add(null);
        return types;
    }

    private static boolean isNonCyclicalType(String type) {
        if (type == null) return false;
        if (type.endsWith("[]")) return true;
        return isPrimitive(type);
    }

    private static boolean isPrimitive(String type) {
        return "int".equals(type) || "long".equals(type) || "float".equals(type)
                || "double".equals(type) || "boolean".equals(type)
                || "char".equals(type) || "byte".equals(type) || "short".equals(type);
    }

    private static Transfer transfer(BasicBlock block, List<BytecodeInstruction> instrs,
                                     int nLocals, int mStack,
                                     NC in, BytecodeSharingAnalysis.Result sharing,
                                     CyclicityEffects.Summary summary,
                                     List<NC> before, List<NC> after) {
        return transfer(block, instrs, nLocals, mStack, in, sharing, summary, before, after, null);
    }

    private static Transfer transfer(BasicBlock block, List<BytecodeInstruction> instrs,
                                     int nLocals, int mStack,
                                     NC in, BytecodeSharingAnalysis.Result sharing,
                                     CyclicityEffects.Summary summary,
                                     List<NC> before, List<NC> after,
                                     List<List<String>> stackBefore) {
        Frame frame = new Frame(nLocals, mStack);
        NC nc = in;

        for (int i = 0; i < instrs.size(); i++) {
            BytecodeInstruction instr = instrs.get(i);
            if (before != null) before.add(nc);
            if (stackBefore != null) stackBefore.add(new ArrayList<String>(frame.stack));
            nc = apply(instr, frame, nc, sharing.before(block, i), summary);
            if (after != null) after.add(nc);
        }
        return new Transfer(frame, nc);
    }

    private static NC apply(BytecodeInstruction instr, Frame frame, NC nc, Sh sh,
                            CyclicityEffects.Summary summary) {
        if (instr instanceof LoadInstruction) {
            int idx = ((LoadInstruction) instr).getIndex();
            String var = idx < frame.locals.size() ? frame.locals.get(idx) : "l" + idx;
            frame.stack.addLast(var);

        } else if (instr instanceof StoreInstruction) {
            int idx = ((StoreInstruction) instr).getIndex();
            String top = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            while (frame.locals.size() <= idx) frame.locals.add("l" + frame.locals.size());
            frame.locals.set(idx, top);

        } else if (instr instanceof NewInstruction) {
            String v = frame.fresh();
            nc = CyclicityDenotation.nceNew(v).apply(nc);
            frame.stack.addLast(v);

        } else if (instr instanceof ConstInstruction) {
            String v = frame.fresh();
            nc = CyclicityDenotation.nceNull(v).apply(nc);
            frame.stack.addLast(v);

        } else if (instr instanceof DupInstruction) {
            String top = frame.stack.isEmpty() ? frame.fresh() : frame.stack.peekLast();
            frame.stack.addLast(top);

        } else if (instr instanceof NegInstruction || instr instanceof OpaqueUnaryInstruction) {
            // pop a number, push its negation (an int — non-cyclic, like any fresh
            // primitive; we just leave it out of NC, which is the conservative default).
            if (!frame.stack.isEmpty()) frame.stack.pollLast();
            frame.stack.addLast(frame.fresh());

        } else if (instr instanceof StackShuffleInstruction) {
            // swap / dup-with-burial: pure element permutation reusing value-ids, so a
            // duplicate carries the same (non-)cyclicity fact as its original.
            StackShuffleInstruction.apply(((StackShuffleInstruction) instr).getKind(),
                    frame.stack, frame::fresh);

        } else if (instr instanceof CatchInstruction) {
            // Handler entry: discard the stack, push a fresh exception ref. The
            // exception is left POSSIBLY-CYCLIC (not added to NC): in Java every
            // exception is cyclical via its `cause` field (TOPLAS 2010 §1).
            frame.stack.clear();
            frame.stack.addLast(frame.fresh());

        } else if (instr instanceof PopInstruction) {
            int cnt = ((PopInstruction) instr).getCount();
            for (int c = 0; c < cnt && !frame.stack.isEmpty(); c++) frame.stack.pollLast();

        } else if (instr instanceof GetFieldInstruction) {
            GetFieldInstruction gf = (GetFieldInstruction) instr;
            String receiver = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            String res = frame.fresh();
            nc = CyclicityDenotation.nceField(receiver, res, gf.isPrimitiveField()).apply(nc);
            frame.stack.addLast(res);

        } else if (instr instanceof PutFieldInstruction) {
            String value = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            String receiver = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            if (!nc.contains(value) || BytecodeSharingAnalysis.shares(sh, value, receiver)) {
                nc = nc.withoutAll(BytecodeSharingAnalysis.varsSharingWith(sh, receiver));
            }

        } else if (instr instanceof AddInstruction || instr instanceof SubInstruction || instr instanceof MulInstruction || instr instanceof DivInstruction || instr instanceof ShlInstruction || instr instanceof ShrInstruction || instr instanceof OpaqueIntOpInstruction) {
            if (!frame.stack.isEmpty()) frame.stack.pollLast();
            if (!frame.stack.isEmpty()) frame.stack.pollLast();
            String v = frame.fresh();
            nc = nc.withVar(v);
            frame.stack.addLast(v);

        } else if (instr instanceof IncInstruction) {
            int idx = ((IncInstruction) instr).getIndex();
            if (idx < frame.locals.size()) {
                String old = frame.locals.get(idx);
                String v = frame.fresh();
                if (nc.contains(old)) nc = nc.withVar(v);
                frame.locals.set(idx, v);
            }

        } else if (instr instanceof IfEqOfTypeInstruction) {
            if (!frame.stack.isEmpty()) frame.stack.pollLast();

        } else if (instr instanceof IfNeOfTypeInstruction) {
            if (!frame.stack.isEmpty()) frame.stack.pollLast();

        } else if (instr instanceof IfCmpInstruction) {
            if (!frame.stack.isEmpty()) frame.stack.pollLast();
            if (!frame.stack.isEmpty()) frame.stack.pollLast();

        } else if (instr instanceof ArrayLengthInstruction) {
            if (!frame.stack.isEmpty()) frame.stack.pollLast();
            String v = frame.fresh();
            nc = nc.withVar(v);                  // length is a non-cyclic int
            frame.stack.addLast(v);

        } else if (instr instanceof NewArrayInstruction) {
            for (int d = 0; d < ((NewArrayInstruction) instr).getDimensions()
                    && !frame.stack.isEmpty(); d++) frame.stack.pollLast();
            String v = frame.fresh();
            nc = nc.withVar(v);                  // a freshly allocated array is non-cyclic
            frame.stack.addLast(v);

        } else if (instr instanceof ArrayLoadInstruction) {
            boolean prim = !((ArrayLoadInstruction) instr).isReferenceElement();
            if (!frame.stack.isEmpty()) frame.stack.pollLast();          // index
            String array = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            String res = frame.fresh();
            nc = CyclicityDenotation.nceField(array, res, prim).apply(nc);
            frame.stack.addLast(res);

        } else if (instr instanceof ArrayStoreInstruction) {
            String value = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            if (!frame.stack.isEmpty()) frame.stack.pollLast();          // index
            String array = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            if (((ArrayStoreInstruction) instr).isReferenceElement()
                    && (!nc.contains(value) || BytecodeSharingAnalysis.shares(sh, value, array))) {
                nc = nc.withoutAll(BytecodeSharingAnalysis.varsSharingWith(sh, array));
            }

        } else if (instr instanceof GetStaticInstruction) {
            String v = frame.fresh();
            if (((GetStaticInstruction) instr).isPrimitive()) nc = nc.withVar(v);
            frame.stack.addLast(v);              // a static reference: left possibly-cyclic

        } else if (instr instanceof PutStaticInstruction) {
            if (!frame.stack.isEmpty()) frame.stack.pollLast();

        } else if (instr instanceof CallInstruction) {
            nc = applyCall((CallInstruction) instr, frame, nc, sh, summary);
        }
        return nc;
    }

    private static NC applyCall(CallInstruction call, Frame frame, NC nc, Sh sh,
                                CyclicityEffects.Summary summary) {
        // Actuals: p params, plus the receiver unless static. The arg index then
        // aligns with the callee's local index in both cases (static local k = param k).
        int argc = call.getActualCount();
        List<String> args = new ArrayList<String>();
        for (int i = 0; i < argc; i++) {
            if (!frame.stack.isEmpty()) args.add(0, frame.stack.pollLast());
        }

        if ("<init>".equals(call.getMethodName()) && !args.isEmpty()) {
            String receiver = args.get(0);
            for (int i = 1; i < args.size(); i++) {
                String arg = args.get(i);
                if (!nc.contains(arg) || BytecodeSharingAnalysis.shares(sh, receiver, arg)) {
                    nc = nc.withoutAll(BytecodeSharingAnalysis.varsSharingWith(sh, receiver));
                }
            }
        } else {
            // Only the callee's mutated parameters (and everything sharing with the
            // corresponding actuals) may become cyclic. Without a summary, every
            // argument is conservatively affected (sound worst case).
            Set<Integer> mutated = summary == null ? null : summary.mutatedOf(call.getMethodName());
            Set<String> affected = new LinkedHashSet<String>();
            for (int i = 0; i < args.size(); i++) {
                if (mutated == null || mutated.contains(Integer.valueOf(i))) {
                    affected.addAll(BytecodeSharingAnalysis.varsSharingWith(sh, args.get(i)));
                }
            }
            nc = nc.withoutAll(affected);
        }

        if (!"void".equals(call.getReturnType())) {
            String res = frame.fresh();
            // The return value is acyclic iff every argument it may reach is
            // non-cyclic at the call (methods build results from fresh nodes).
            // Without a summary the return is conservatively left cyclic.
            Set<Integer> returnReaches = summary == null ? null
                    : summary.returnReachesOf(call.getMethodName());
            if (returnReaches != null) {
                boolean acyclic = true;
                for (int j : returnReaches) {
                    // Negative sentinels are never inferable acyclic (audit U3): STATIC_TAINT
                    // — the return may be a static-held structure of unknown cyclicity;
                    // SELF_CYCLIC — the callee returns a fresh structure it made self-cyclic
                    // (e.g. n.next = n). Otherwise j is a parameter index; the return is cyclic
                    // if that actual is.
                    if (j == CyclicityEffects.STATIC_TAINT
                            || j == CyclicityEffects.SELF_CYCLIC
                            || (j >= 0 && j < args.size() && !nc.contains(args.get(j)))) {
                        acyclic = false;
                        break;
                    }
                }
                if (acyclic) nc = nc.withVar(res);
            }
            frame.stack.addLast(res);
        }
        return nc;
    }

    private static NC remap(Transfer out, int succLocals, int succStack) {
        List<String> actuals = new ArrayList<String>();
        List<String> canon = new ArrayList<String>();
        String[] stack = out.frame.stack.toArray(new String[0]);

        for (int i = 0; i < succLocals; i++) {
            actuals.add(i < out.frame.locals.size() ? out.frame.locals.get(i) : "0");
            canon.add("l" + i);
        }
        for (int i = 0; i < succStack; i++) {
            actuals.add(i < stack.length ? stack[i] : "0");
            canon.add("s" + i);
        }

        Set<String> nc = new LinkedHashSet<String>();
        for (int i = 0; i < canon.size(); i++) {
            if (out.nc.contains(actuals.get(i))) nc.add(canon.get(i));
        }
        return NC.of(nc);
    }

    private static int[] simulateCounts(List<BytecodeInstruction> instrs, int nLocals, int mStack) {
        for (BytecodeInstruction instr : instrs) {
            if (instr instanceof LoadInstruction) {
                int idx = ((LoadInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
                mStack++;
            } else if (instr instanceof StoreInstruction) {
                int idx = ((StoreInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof NewInstruction
                    || instr instanceof ConstInstruction
                    || instr instanceof DupInstruction) {
                mStack++;
            } else if (instr instanceof StackShuffleInstruction) {
                mStack += ((StackShuffleInstruction) instr).stackDelta();
            } else if (instr instanceof NegInstruction || instr instanceof OpaqueUnaryInstruction) {
                /* net 0 */
            } else if (instr instanceof CatchInstruction) {
                mStack = 1;
            } else if (instr instanceof PopInstruction) {
                mStack = Math.max(0, mStack - ((PopInstruction) instr).getCount());
            } else if (instr instanceof PutFieldInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (instr instanceof AddInstruction || instr instanceof SubInstruction || instr instanceof MulInstruction || instr instanceof DivInstruction || instr instanceof ShlInstruction || instr instanceof ShrInstruction || instr instanceof OpaqueIntOpInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof IncInstruction) {
                int idx = ((IncInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
            } else if (instr instanceof IfEqOfTypeInstruction
                    || instr instanceof IfNeOfTypeInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof IfCmpInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (instr instanceof ArrayLengthInstruction) {
                /* net 0 */
            } else if (instr instanceof NewArrayInstruction) {
                mStack = Math.max(0, mStack - ((NewArrayInstruction) instr).getDimensions() + 1);
            } else if (instr instanceof ArrayLoadInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof ArrayStoreInstruction) {
                mStack = Math.max(0, mStack - 3);
            } else if (instr instanceof GetStaticInstruction) {
                mStack++;
            } else if (instr instanceof PutStaticInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof CallInstruction) {
                CallInstruction call = (CallInstruction) instr;
                mStack = Math.max(0, mStack - call.getActualCount());
                if (!"void".equals(call.getReturnType())) mStack++;
            }
        }
        return new int[]{nLocals, mStack};
    }

    public static final class Result {
        private final Map<BasicBlock, NC> entryNC;
        private final Map<BasicBlock, List<NC>> beforeInstruction;
        private final Map<BasicBlock, List<NC>> afterInstruction;
        private final Map<BasicBlock, List<List<String>>> stackBefore;

        private Result(Map<BasicBlock, NC> entryNC, Map<BasicBlock, List<NC>> beforeInstruction,
                       Map<BasicBlock, List<NC>> afterInstruction,
                       Map<BasicBlock, List<List<String>>> stackBefore) {
            this.entryNC = Collections.unmodifiableMap(new LinkedHashMap<BasicBlock, NC>(entryNC));
            this.beforeInstruction = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, List<NC>>(beforeInstruction));
            this.afterInstruction = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, List<NC>>(afterInstruction));
            this.stackBefore = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, List<List<String>>>(stackBefore));
        }

        static Result empty() {
            return new Result(Collections.<BasicBlock, NC>emptyMap(),
                    Collections.<BasicBlock, List<NC>>emptyMap(),
                    Collections.<BasicBlock, List<NC>>emptyMap(),
                    Collections.<BasicBlock, List<List<String>>>emptyMap());
        }

        /**
         * The analysis's own value-named operand stack just before instruction
         * {@code i} of {@code block} (index 0 = base).  Lets clients identify the
         * receiver/value of a getfield/putfield by the analysis's variable names,
         * so {@link #before} membership tests refer to the right value.
         */
        public List<String> stackBefore(BasicBlock block, int instructionIndex) {
            List<List<String>> states = stackBefore.get(block);
            if (states == null || instructionIndex < 0 || instructionIndex >= states.size()) {
                return Collections.<String>emptyList();
            }
            return states.get(instructionIndex);
        }

        public NC entryNC(BasicBlock block) {
            NC nc = entryNC.get(block);
            return nc == null ? NC.empty() : nc;
        }

        public NC before(BasicBlock block, int instructionIndex) {
            List<NC> states = beforeInstruction.get(block);
            if (states == null || instructionIndex < 0 || instructionIndex >= states.size()) {
                return entryNC(block);
            }
            return states.get(instructionIndex);
        }

        public NC after(BasicBlock block, int instructionIndex) {
            List<NC> states = afterInstruction.get(block);
            if (states == null || instructionIndex < 0 || instructionIndex >= states.size()) {
                return before(block, instructionIndex);
            }
            return states.get(instructionIndex);
        }
    }

    private static final class Transfer {
        final Frame frame;
        final NC nc;

        Transfer(Frame frame, NC nc) {
            this.frame = frame;
            this.nc = nc;
        }
    }

    private static final class Frame {
        final List<String> locals = new ArrayList<String>();
        final Deque<String> stack = new ArrayDeque<String>();
        int fresh;

        Frame(int nLocals, int mStack) {
            for (int i = 0; i < nLocals; i++) locals.add("l" + i);
            for (int i = 0; i < mStack; i++) stack.addLast("s" + i);
        }

        String fresh() {
            return "t" + fresh++;
        }
    }
}
