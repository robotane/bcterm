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

import fr.univreunion.bcterm.analysis.sharing.Sh;
import fr.univreunion.bcterm.analysis.sharing.SharingPair;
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
        CFG cfg = method.getCfg();
        List<BasicBlock> blocks = cfg.getBlocks();
        if (blocks.isEmpty()) return Result.empty();

        Map<BasicBlock, int[]> frameAt = computeFrames(cfg, blocks.get(0), initLocals);
        Map<BasicBlock, State> entry = new LinkedHashMap<BasicBlock, State>();
        BasicBlock start = blocks.get(0);
        entry.put(start, initialState(method, initLocals, nonCyclicInputs));

        boolean changed;
        int guard = 0;
        do {
            changed = false;
            guard++;
            for (BasicBlock block : blocks) {
                State in = entry.get(block);
                int[] frame = frameAt.get(block);
                if (in == null || frame == null) continue;

                Transfer out = transfer(block.getInstructions(), frame[0], frame[1],
                        in, null, null, null);
                for (BasicBlock succ : cfg.successorsOf(block)) {
                    int[] succFrame = frameAt.get(succ);
                    if (succFrame == null) continue;
                    State candidate = remap(out, succFrame[0], succFrame[1]);
                    State previous = entry.get(succ);
                    State joined = previous == null ? candidate : previous.join(candidate);
                    if (!joined.equals(previous)) {
                        entry.put(succ, joined);
                        changed = true;
                    }
                }
            }
        } while (changed && guard < 32);

        Map<BasicBlock, List<NC>> before = new LinkedHashMap<BasicBlock, List<NC>>();
        Map<BasicBlock, List<NC>> after = new LinkedHashMap<BasicBlock, List<NC>>();
        Map<BasicBlock, List<Set<String>>> fieldWriteAffected =
                new LinkedHashMap<BasicBlock, List<Set<String>>>();
        for (BasicBlock block : blocks) {
            State in = entry.get(block);
            int[] frame = frameAt.get(block);
            if (in == null || frame == null) continue;
            List<NC> states = new ArrayList<NC>();
            List<NC> afterStates = new ArrayList<NC>();
            List<Set<String>> affected = new ArrayList<Set<String>>();
            transfer(block.getInstructions(), frame[0], frame[1],
                    in, states, afterStates, affected);
            before.put(block, Collections.unmodifiableList(states));
            after.put(block, Collections.unmodifiableList(afterStates));
            fieldWriteAffected.put(block, Collections.unmodifiableList(affected));
        }

        Map<BasicBlock, NC> entryNC = new LinkedHashMap<BasicBlock, NC>();
        for (Map.Entry<BasicBlock, State> e : entry.entrySet()) {
            entryNC.put(e.getKey(), e.getValue().nc);
        }
        return new Result(entryNC, before, after, fieldWriteAffected);
    }

    private static Map<BasicBlock, int[]> computeFrames(CFG cfg, BasicBlock entry, int initLocals) {
        Map<BasicBlock, int[]> frameAt = new LinkedHashMap<BasicBlock, int[]>();
        frameAt.put(entry, new int[]{initLocals, 0});

        Deque<BasicBlock> queue = new ArrayDeque<BasicBlock>();
        Set<BasicBlock> queued = new LinkedHashSet<BasicBlock>();
        queue.add(entry);
        queued.add(entry);

        while (!queue.isEmpty()) {
            BasicBlock block = queue.poll();
            int[] frame = frameAt.get(block);
            int[] exit = simulateCounts(block.getInstructions(), frame[0], frame[1]);
            for (BasicBlock succ : cfg.successorsOf(block)) {
                if (!frameAt.containsKey(succ)) {
                    frameAt.put(succ, new int[]{exit[0], exit[1]});
                    queue.add(succ);
                    queued.add(succ);
                }
            }
        }
        return frameAt;
    }

    private static State initialState(Method method, int initLocals,
                                      Set<Integer> nonCyclicInputs) {
        Set<String> nc = new LinkedHashSet<String>();
        Sh sh = Sh.empty();
        List<String> types = initialLocalTypes(method, initLocals);
        for (int i = 0; i < initLocals; i++) {
            String v = "l" + i;
            String type = i < types.size() ? types.get(i) : null;
            if (isNonCyclicalType(type) || nonCyclicInputs.contains(Integer.valueOf(i))) {
                nc.add(v);
            }
            if (isReferenceLike(type)) sh = sh.union(Sh.pair(v, v));
        }
        return new State(NC.of(nc), sh);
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

    private static boolean isReferenceLike(String type) {
        return type == null || !isPrimitive(type);
    }

    private static boolean isPrimitive(String type) {
        return "int".equals(type) || "long".equals(type) || "float".equals(type)
                || "double".equals(type) || "boolean".equals(type)
                || "char".equals(type) || "byte".equals(type) || "short".equals(type);
    }

    private static Transfer transfer(List<BytecodeInstruction> instrs, int nLocals, int mStack,
                                     State in, List<NC> before, List<NC> after,
                                     List<Set<String>> fieldWriteAffected) {
        Frame frame = new Frame(nLocals, mStack);
        NC nc = in.nc;
        Sh sh = in.sh;

        for (BytecodeInstruction instr : instrs) {
            if (before != null) before.add(nc);
            if (fieldWriteAffected != null) {
                fieldWriteAffected.add(putFieldAffected(instr, frame, sh));
            }
            Step step = apply(instr, frame, nc, sh);
            nc = step.nc;
            sh = step.sh;
            if (after != null) after.add(nc);
        }
        return new Transfer(frame, nc, sh);
    }

    private static Set<String> putFieldAffected(BytecodeInstruction instr, Frame frame, Sh sh) {
        if (!(instr instanceof PutFieldInstruction)) return Collections.emptySet();
        String[] stack = frame.stack.toArray(new String[0]);
        if (stack.length < 2) return Collections.emptySet();
        String receiver = stack[stack.length - 2];
        return varsSharingWith(sh, receiver);
    }

    private static Step apply(BytecodeInstruction instr, Frame frame, NC nc, Sh sh) {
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
            sh = sh.union(Sh.pair(v, v));
            frame.stack.addLast(v);

        } else if (instr instanceof ConstInstruction) {
            String v = frame.fresh();
            nc = CyclicityDenotation.nceNull(v).apply(nc);
            frame.stack.addLast(v);

        } else if (instr instanceof DupInstruction) {
            String top = frame.stack.isEmpty() ? frame.fresh() : frame.stack.peekLast();
            frame.stack.addLast(top);

        } else if (instr instanceof GetFieldInstruction) {
            GetFieldInstruction gf = (GetFieldInstruction) instr;
            String receiver = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            String res = frame.fresh();
            nc = CyclicityDenotation.nceField(receiver, res, gf.isPrimitiveField()).apply(nc);
            sh = fieldReadSharing(sh, receiver, res);
            frame.stack.addLast(res);

        } else if (instr instanceof PutFieldInstruction) {
            String value = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            String receiver = frame.stack.isEmpty() ? frame.fresh() : frame.stack.pollLast();
            if (!nc.contains(value) || shares(sh, value, receiver)) {
                nc = nc.withoutAll(varsSharingWith(sh, receiver));
            }
            sh = fieldWriteSharing(sh, receiver, value);

        } else if (instr instanceof AddInstruction) {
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

        } else if (instr instanceof CallInstruction) {
            Step callStep = applyCall((CallInstruction) instr, frame, nc, sh);
            nc = callStep.nc;
            sh = callStep.sh;
        }
        return new Step(nc, sh);
    }

    private static Step applyCall(CallInstruction call, Frame frame, NC nc, Sh sh) {
        int p = call.getParameterCount();
        List<String> args = new ArrayList<String>();
        for (int i = 0; i <= p; i++) {
            if (!frame.stack.isEmpty()) args.add(0, frame.stack.pollLast());
        }

        if ("<init>".equals(call.getMethodName()) && !args.isEmpty()) {
            String receiver = args.get(0);
            for (int i = 1; i < args.size(); i++) {
                String arg = args.get(i);
                if (!nc.contains(arg) || shares(sh, receiver, arg)) {
                    nc = nc.withoutAll(varsSharingWith(sh, receiver));
                }
                sh = sh.union(Sh.pair(receiver, arg));
            }
        } else {
            Set<String> affected = new LinkedHashSet<String>();
            for (String arg : args) affected.addAll(varsSharingWith(sh, arg));
            nc = nc.withoutAll(affected);
        }

        if (!"void".equals(call.getReturnType())) {
            String res = frame.fresh();
            frame.stack.addLast(res);
        }
        return new Step(nc, sh);
    }

    private static Sh fieldReadSharing(Sh sh, String receiver, String res) {
        Sh out = sh.union(Sh.pair(receiver, res)).union(Sh.pair(res, res));
        for (SharingPair p : sh.getPairs()) {
            if (p.a.equals(receiver)) out = out.union(Sh.pair(res, p.b));
            if (p.b.equals(receiver)) out = out.union(Sh.pair(res, p.a));
        }
        return out;
    }

    private static Sh fieldWriteSharing(Sh sh, String receiver, String value) {
        Sh out = sh.union(Sh.pair(receiver, value));
        Set<String> rs = varsSharingWith(sh, receiver);
        Set<String> vs = varsSharingWith(sh, value);
        rs.add(receiver);
        vs.add(value);
        for (String r : rs) {
            for (String v : vs) out = out.union(Sh.pair(r, v));
        }
        return out;
    }

    private static Set<String> varsSharingWith(Sh sh, String v) {
        Set<String> vars = new LinkedHashSet<String>();
        Deque<String> todo = new ArrayDeque<String>();
        vars.add(v);
        todo.add(v);
        while (!todo.isEmpty()) {
            String current = todo.poll();
            for (SharingPair p : sh.getPairs()) {
                String next = null;
                if (p.a.equals(current)) next = p.b;
                if (p.b.equals(current)) next = p.a;
                if (next != null && vars.add(next)) todo.add(next);
            }
        }
        return vars;
    }

    private static boolean shares(Sh sh, String a, String b) {
        return varsSharingWith(sh, a).contains(b);
    }

    private static State remap(Transfer out, int succLocals, int succStack) {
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
        Sh sh = Sh.empty();
        for (int i = 0; i < canon.size(); i++) {
            if (out.nc.contains(actuals.get(i))) nc.add(canon.get(i));
        }
        for (int i = 0; i < canon.size(); i++) {
            for (int j = i; j < canon.size(); j++) {
                String ai = actuals.get(i);
                String aj = actuals.get(j);
                if (shares(out.sh, ai, aj)) sh = sh.union(Sh.pair(canon.get(i), canon.get(j)));
            }
        }
        return new State(NC.of(nc), sh);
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
            } else if (instr instanceof PutFieldInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (instr instanceof AddInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof IncInstruction) {
                int idx = ((IncInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
            } else if (instr instanceof IfEqOfTypeInstruction
                    || instr instanceof IfNeOfTypeInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof IfCmpInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (instr instanceof CallInstruction) {
                CallInstruction call = (CallInstruction) instr;
                mStack = Math.max(0, mStack - (call.getParameterCount() + 1));
                if (!"void".equals(call.getReturnType())) mStack++;
            }
        }
        return new int[]{nLocals, mStack};
    }

    public static final class Result {
        private final Map<BasicBlock, NC> entryNC;
        private final Map<BasicBlock, List<NC>> beforeInstruction;
        private final Map<BasicBlock, List<NC>> afterInstruction;
        private final Map<BasicBlock, List<Set<String>>> fieldWriteAffected;

        private Result(Map<BasicBlock, NC> entryNC, Map<BasicBlock, List<NC>> beforeInstruction,
                       Map<BasicBlock, List<NC>> afterInstruction,
                       Map<BasicBlock, List<Set<String>>> fieldWriteAffected) {
            this.entryNC = Collections.unmodifiableMap(new LinkedHashMap<BasicBlock, NC>(entryNC));
            this.beforeInstruction = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, List<NC>>(beforeInstruction));
            this.afterInstruction = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, List<NC>>(afterInstruction));
            this.fieldWriteAffected = Collections.unmodifiableMap(
                    new LinkedHashMap<BasicBlock, List<Set<String>>>(fieldWriteAffected));
        }

        static Result empty() {
            return new Result(Collections.<BasicBlock, NC>emptyMap(),
                    Collections.<BasicBlock, List<NC>>emptyMap(),
                    Collections.<BasicBlock, List<NC>>emptyMap(),
                    Collections.<BasicBlock, List<Set<String>>>emptyMap());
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

        public Set<String> fieldWriteAffected(BasicBlock block, int instructionIndex) {
            List<Set<String>> states = fieldWriteAffected.get(block);
            if (states == null || instructionIndex < 0 || instructionIndex >= states.size()) {
                return Collections.emptySet();
            }
            return states.get(instructionIndex);
        }
    }

    private static final class State {
        final NC nc;
        final Sh sh;

        State(NC nc, Sh sh) {
            this.nc = nc;
            this.sh = sh;
        }

        State join(State other) {
            return new State(nc.intersect(other.nc), sh.union(other.sh));
        }

        @Override
        public boolean equals(Object obj) {
            if (!(obj instanceof State)) return false;
            State other = (State) obj;
            return nc.equals(other.nc) && sh.equals(other.sh);
        }

        @Override
        public int hashCode() {
            return 31 * nc.hashCode() + sh.hashCode();
        }
    }

    private static final class Transfer {
        final Frame frame;
        final NC nc;
        final Sh sh;

        Transfer(Frame frame, NC nc, Sh sh) {
            this.frame = frame;
            this.nc = nc;
            this.sh = sh;
        }
    }

    private static final class Step {
        final NC nc;
        final Sh sh;

        Step(NC nc, Sh sh) {
            this.nc = nc;
            this.sh = sh;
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
