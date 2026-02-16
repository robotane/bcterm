package fr.univreunion.bcterm.clp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import fr.univreunion.bcterm.bytecode.AddInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLengthInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLoadInstruction;
import fr.univreunion.bcterm.bytecode.ArrayStoreInstruction;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DivInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.GetStaticInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.MulInstruction;
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueIntOpInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueUnaryInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
import fr.univreunion.bcterm.bytecode.ShlInstruction;
import fr.univreunion.bcterm.bytecode.ShrInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.bytecode.SubInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Promotes an integer instance field used as a loop counter <em>through trivial
 * accessor calls</em> ({@code getF()}/{@code setF(x)}) to a synthetic ghost local,
 * so the ITS abstraction tracks the field's value as a state dimension. This is the
 * call-bearing companion of {@link FieldGhostPromotion} (which handles the no-call
 * {@code this.f} idiom and bails the moment a call appears): the counter here lives
 * behind getter/setter calls on a possibly nested receiver path such as
 * {@code c.e.f} (costa09-example_4, Family B "field-through-summary").
 *
 * <p>A loop {@code while (P.getF() > 0) { …; P.setF(P.getF() - 1); }} is otherwise
 * unrankable: the field is read/written only inside the accessor callees, so the
 * caller's back-edge carries no decrease. Once promoted, the getter call reads the
 * ghost ({@code denotGetfieldToGhost}, same stack arity as a getter: pop receiver,
 * push value) and the setter call writes it ({@code denotPutfieldFromGhost}, same
 * arity as a 1-arg setter: pop receiver and value). The block then contains no
 * "effective" call and is exported through the ordinary call-free composition, where
 * the ghost decrease becomes visible to the ranker.
 *
 * <p><b>Soundness gate.</b> The ghost mirrors the field of exactly one object, namely
 * the one the setter's receiver path {@code P} denotes; an unmodelled write to that
 * object's field would make a non-terminating loop look terminating (example_5's
 * aliased {@code i++; x.i--}). Promotion therefore requires, conservatively:
 * <ul>
 *   <li><b>every</b> call in the method is a recognised trivial accessor — a getter
 *       {@code {aload_0; getfield f; ireturn}} or a setter
 *       {@code {aload_0; iload_1; putfield f; return}} — so no unknown callee can
 *       write the field through an alias;</li>
 *   <li>there is <b>exactly one</b> setter call (the unique writer of the counter
 *       field {@code f}) and <b>no direct</b> {@code putfield f} anywhere — two
 *       writers (the aliased-cancel barrier) leave the loop soundly UNKNOWN;</li>
 *   <li>the setter's receiver is a <b>stable access path</b> {@code P = aload L;
 *       getfield g_1 … g_k}: its base local {@code L} is never stored/iinc'd and no
 *       field on the chain is ever {@code putfield}'d, so {@code P} denotes the same
 *       object on every iteration;</li>
 *   <li>only accessor calls whose receiver is <em>syntactically</em> {@code P} (the
 *       guard read, the read-modify-write read, the write) bind the ghost; a getter
 *       on any other path (e.g. the accumulator {@code a.getF()}) reads a free
 *       integer — sound, since it cannot gate the loop.</li>
 * </ul>
 * Any deviation returns {@link #EMPTY} and the loop stays soundly UNKNOWN. Receiver
 * paths are recovered by a small reference-path symbolic execution over the CFG
 * (calls split blocks, so a receiver is often pushed in the predecessor block).
 */
public final class AccessorFieldGhostPromotion {

    /** The promotion result: which accessor calls become ghost reads/writes. */
    public static final class Result {
        /**
         * Accessor call (identity) → ghost slot when its receiver is the promoted
         * path {@code P} (a getter reads / a setter writes the ghost), or {@code -1}
         * for a recognised accessor on another path (read free / no ghost effect) so
         * the block still routes through the call-free composition.
         */
        public final Map<BytecodeInstruction, Integer> callGhost;
        /** Number of ghost locals appended above the real locals (0 or 1). */
        public final int ghostCount;

        Result(Map<BytecodeInstruction, Integer> callGhost, int ghostCount) {
            this.callGhost = callGhost;
            this.ghostCount = ghostCount;
        }

        public boolean isEmpty() { return ghostCount == 0; }
    }

    private static final Result EMPTY =
            new Result(new IdentityHashMap<BytecodeInstruction, Integer>(), 0);

    private AccessorFieldGhostPromotion() {}

    /** A recognised trivial accessor: the field it touches and the read/write kind. */
    private static final class Accessor {
        final boolean setter;
        final String field;
        Accessor(boolean setter, String field) { this.setter = setter; this.field = field; }
    }

    /** A reference value built by {@code aload L; getfield g_1 … g_k} (a stable path). */
    private static final class RefPath {
        final int base;
        final List<String> fields;
        RefPath(int base, List<String> fields) { this.base = base; this.fields = fields; }
        RefPath extend(String f) {
            List<String> ext = new ArrayList<String>(fields);
            ext.add(f);
            return new RefPath(base, ext);
        }
        @Override public boolean equals(Object o) {
            if (!(o instanceof RefPath)) return false;
            RefPath p = (RefPath) o;
            return base == p.base && fields.equals(p.fields);
        }
        @Override public int hashCode() { return base * 31 + fields.hashCode(); }
    }

    /** Symbolic stack marker for a value that is not a tracked reference path. */
    private static final Object OPAQUE = new Object();

    /**
     * Computes the promotable accessor-field counter of {@code method} and assigns it
     * the ghost local slot {@code firstGhostSlot} (= the method's real local count).
     * Returns {@link #EMPTY} when the strict idiom/soundness gate is not met.
     */
    public static Result analyze(Method method, Program program, int firstGhostSlot) {
        if (method == null || program == null) return EMPTY;
        CFG cfg = method.getCfg();
        if (cfg == null) return EMPTY;
        List<BasicBlock> blocks = cfg.getBlocks();
        if (blocks == null || blocks.isEmpty()) return EMPTY;

        // (1) Every call must be a recognised trivial accessor — otherwise an unknown
        // callee could write the counter field through an alias (unsound).
        IdentityHashMap<CallInstruction, Accessor> accessors =
                new IdentityHashMap<CallInstruction, Accessor>();
        for (BasicBlock b : blocks) {
            for (BytecodeInstruction in : b.getInstructions()) {
                if (in instanceof CallInstruction) {
                    Accessor a = resolveAccessor(program, (CallInstruction) in);
                    if (a == null) return EMPTY;
                    accessors.put((CallInstruction) in, a);
                }
            }
        }
        if (accessors.isEmpty()) return EMPTY;       // no accessor calls — not our case

        // (2) Exactly one setter call: the unique writer of the counter field f.
        CallInstruction setterCall = null;
        for (Map.Entry<CallInstruction, Accessor> e : accessors.entrySet()) {
            if (e.getValue().setter) {
                if (setterCall != null) return EMPTY;   // two writers (aliased-cancel barrier)
                setterCall = e.getKey();
            }
        }
        if (setterCall == null) return EMPTY;            // no decrement — nothing to rank
        String f = accessors.get(setterCall).field;

        // No direct putfield of f (a write invisible to the ghost).
        if (putfieldExists(blocks, f)) return EMPTY;

        // (3) Receiver paths via reference-path symbolic execution.
        Map<BasicBlock, Object[]> entry = symbolicEntryStacks(method, cfg, blocks, accessors);
        if (entry == null) return EMPTY;                 // an unmodelled stack effect — bail

        RefPath p = receiverPath(setterCall, blocks, entry, accessors);
        if (p == null) return EMPTY;                     // receiver not a clean stable path

        // The base local and every chain field must be stable so P denotes one object.
        if (localWritten(blocks, p.base)) return EMPTY;
        for (String g : p.fields) if (putfieldExists(blocks, g)) return EMPTY;

        // (4) Bind the accessor calls on P to the ghost; others read free (-1).
        IdentityHashMap<BytecodeInstruction, Integer> callGhost =
                new IdentityHashMap<BytecodeInstruction, Integer>();
        boolean anyMapped = false;
        for (Map.Entry<CallInstruction, Accessor> e : accessors.entrySet()) {
            CallInstruction c = e.getKey();
            RefPath rp = receiverPath(c, blocks, entry, accessors);
            boolean onP = rp != null && rp.equals(p) && e.getValue().field.equals(f);
            if (onP) { callGhost.put(c, Integer.valueOf(firstGhostSlot)); anyMapped = true; }
            else callGhost.put(c, Integer.valueOf(-1));
        }
        if (!anyMapped) return EMPTY;
        return new Result(callGhost, 1);
    }

    /**
     * Classifies a call to a trivial integer accessor: a getter
     * {@code {aload_0; getfield f}} (non-void) or a setter
     * {@code {aload_0; iload_1; putfield f}} (void). Every dispatch target must
     * classify identically; otherwise {@code null} (an open-world or non-trivial
     * callee, which disqualifies promotion).
     */
    private static Accessor resolveAccessor(Program program, CallInstruction call) {
        if (call.isStatic()) return null;                // a getter/setter has a receiver
        List<String> impls = call.getImplementationClasses();
        if (impls == null || impls.isEmpty()) return null;
        Accessor agreed = null;
        for (String cls : impls) {
            Method m = program.resolve(Collections.singletonList(cls),
                    call.getMethodName(), call.getSignature());
            Accessor a = classify(m);
            if (a == null) return null;
            if (agreed == null) agreed = a;
            else if (agreed.setter != a.setter || !agreed.field.equals(a.field)) return null;
        }
        return agreed;
    }

    /** The accessor kind of method {@code m}, or {@code null} if it is not trivial. */
    private static Accessor classify(Method m) {
        if (m == null || m.isStatic()) return null;
        CFG cfg = m.getCfg();
        if (cfg == null) return null;
        List<BasicBlock> blocks = cfg.getBlocks();
        if (blocks == null || blocks.size() != 1) return null;   // a branch ⇒ not trivial
        List<BytecodeInstruction> in = blocks.get(0).getInstructions();
        boolean nonVoid = !"void".equals(m.getOutputType());
        if (nonVoid && in.size() == 2
                && isAload(in.get(0), 0)
                && in.get(1) instanceof GetFieldInstruction
                && ((GetFieldInstruction) in.get(1)).isPrimitiveField()) {
            return new Accessor(false, ((GetFieldInstruction) in.get(1)).getFieldName());
        }
        if (!nonVoid && in.size() == 3
                && isAload(in.get(0), 0)
                && isAload(in.get(1), 1)
                && in.get(2) instanceof PutFieldInstruction) {
            return new Accessor(true, ((PutFieldInstruction) in.get(2)).getFieldName());
        }
        return null;
    }

    private static boolean isAload(BytecodeInstruction in, int idx) {
        return in instanceof LoadInstruction && ((LoadInstruction) in).getIndex() == idx;
    }

    /** Whether any block writes field {@code name} with a direct {@code putfield}. */
    private static boolean putfieldExists(List<BasicBlock> blocks, String name) {
        for (BasicBlock b : blocks)
            for (BytecodeInstruction in : b.getInstructions())
                if (in instanceof PutFieldInstruction
                        && name.equals(((PutFieldInstruction) in).getFieldName())) return true;
        return false;
    }

    /** Whether local slot {@code k} is ever assigned ({@code store}/{@code iinc}). */
    private static boolean localWritten(List<BasicBlock> blocks, int k) {
        for (BasicBlock b : blocks)
            for (BytecodeInstruction in : b.getInstructions()) {
                if (in instanceof StoreInstruction && ((StoreInstruction) in).getIndex() == k) return true;
                if (in instanceof IncInstruction && ((IncInstruction) in).getIndex() == k) return true;
            }
        return false;
    }

    // =========================================================================
    // Reference-path symbolic execution (bounded; bails to null on any value it
    // cannot model, which is sound — the field stays unpromoted/UNKNOWN).
    // =========================================================================

    /**
     * Fixpoint over the CFG computing each reachable block's entry operand stack as
     * an array of {@link RefPath} / {@link #OPAQUE}. {@code null} if any instruction
     * has an unmodelled stack effect or two predecessors disagree on stack depth.
     */
    private static Map<BasicBlock, Object[]> symbolicEntryStacks(Method method, CFG cfg,
            List<BasicBlock> blocks, Map<CallInstruction, Accessor> accessors) {
        BasicBlock start = method.getStartBlock() != null ? method.getStartBlock() : blocks.get(0);
        Map<BasicBlock, Object[]> entry = new IdentityHashMap<BasicBlock, Object[]>();
        entry.put(start, new Object[0]);
        Deque<BasicBlock> work = new ArrayDeque<BasicBlock>();
        work.add(start);
        while (!work.isEmpty()) {
            BasicBlock b = work.poll();
            Object[] in = entry.get(b);
            Object[] out = simulate(b, in, b.getInstructions().size(), accessors);
            if (out == null) return null;                // unmodelled effect
            for (BasicBlock s : cfg.successorsOf(b)) {
                Object[] prev = entry.get(s);
                Object[] joined = (prev == null) ? out : join(prev, out);
                if (joined == null) return null;         // depth mismatch at a join
                if (prev == null || !Arrays.equals(prev, joined)) {
                    entry.put(s, joined);
                    work.add(s);
                }
            }
        }
        return entry;
    }

    /** Position-wise join: equal paths survive, everything else becomes OPAQUE. */
    private static Object[] join(Object[] a, Object[] b) {
        if (a.length != b.length) return null;
        Object[] r = new Object[a.length];
        for (int i = 0; i < a.length; i++) {
            r[i] = (a[i] != null && a[i].equals(b[i])) ? a[i] : OPAQUE;
        }
        return r;
    }

    /**
     * Simulates the first {@code upto} instructions of {@code block} from entry stack
     * {@code in}, returning the resulting stack, or {@code null} on an unmodelled
     * instruction (bail). Stack elements are {@link RefPath} or {@link #OPAQUE}.
     */
    private static Object[] simulate(BasicBlock block, Object[] in, int upto,
            Map<CallInstruction, Accessor> accessors) {
        List<Object> stack = new ArrayList<Object>(Arrays.asList(in));
        List<BytecodeInstruction> instrs = block.getInstructions();
        for (int i = 0; i < upto; i++) {
            BytecodeInstruction ins = instrs.get(i);
            if (ins instanceof LoadInstruction) {
                stack.add(new RefPath(((LoadInstruction) ins).getIndex(), new ArrayList<String>()));
            } else if (ins instanceof GetFieldInstruction) {
                Object r = pop(stack); if (r == NONE) return null;
                stack.add(r instanceof RefPath
                        ? ((RefPath) r).extend(((GetFieldInstruction) ins).getFieldName())
                        : OPAQUE);
            } else if (ins instanceof PutFieldInstruction) {
                if (pop(stack) == NONE || pop(stack) == NONE) return null;
            } else if (ins instanceof DupInstruction) {
                if (stack.isEmpty()) return null;
                stack.add(stack.get(stack.size() - 1));
            } else if (ins instanceof PopInstruction) {
                for (int k = 0; k < ((PopInstruction) ins).getCount(); k++)
                    if (pop(stack) == NONE) return null;
            } else if (ins instanceof ConstInstruction || ins instanceof NewInstruction
                    || ins instanceof GetStaticInstruction) {
                stack.add(OPAQUE);
            } else if (ins instanceof StoreInstruction) {
                if (pop(stack) == NONE) return null;
            } else if (ins instanceof AddInstruction || ins instanceof SubInstruction
                    || ins instanceof MulInstruction || ins instanceof DivInstruction
                    || ins instanceof ShlInstruction || ins instanceof ShrInstruction
                    || ins instanceof OpaqueIntOpInstruction) {
                if (pop(stack) == NONE || pop(stack) == NONE) return null;
                stack.add(OPAQUE);
            } else if (ins instanceof NegInstruction || ins instanceof OpaqueUnaryInstruction) {
                if (pop(stack) == NONE) return null;
                stack.add(OPAQUE);
            } else if (ins instanceof IncInstruction) {
                /* iinc: no stack effect */
            } else if (ins instanceof ArrayLengthInstruction) {
                if (pop(stack) == NONE) return null;
                stack.add(OPAQUE);
            } else if (ins instanceof ArrayLoadInstruction) {
                if (pop(stack) == NONE || pop(stack) == NONE) return null;
                stack.add(OPAQUE);
            } else if (ins instanceof ArrayStoreInstruction) {
                if (pop(stack) == NONE || pop(stack) == NONE || pop(stack) == NONE) return null;
            } else if (ins instanceof PutStaticInstruction) {
                if (pop(stack) == NONE) return null;
            } else if (ins instanceof IfEqOfTypeInstruction || ins instanceof IfNeOfTypeInstruction) {
                if (pop(stack) == NONE) return null;     // compare-to-zero / null
            } else if (ins instanceof IfCmpInstruction) {
                if (pop(stack) == NONE || pop(stack) == NONE) return null;
            } else if (ins instanceof CallInstruction) {
                Accessor a = accessors.get(ins);
                if (a == null) return null;              // non-accessor call (shouldn't reach)
                int argc = ((CallInstruction) ins).getActualCount();
                for (int k = 0; k < argc; k++) if (pop(stack) == NONE) return null;
                if (!a.setter) stack.add(OPAQUE);        // getter pushes its (free) result
            } else {
                return null;                             // unmodelled — bail (sound)
            }
        }
        return stack.toArray();
    }

    private static final Object NONE = new Object();

    private static Object pop(List<Object> stack) {
        if (stack.isEmpty()) return NONE;
        return stack.remove(stack.size() - 1);
    }

    /**
     * The receiver reference path of an accessor {@code call}, or {@code null} if the
     * receiver is not a tracked stable path. The receiver sits {@code actualCount}
     * deep from the top (below the pushed argument, for a setter).
     */
    private static RefPath receiverPath(CallInstruction call, List<BasicBlock> blocks,
            Map<BasicBlock, Object[]> entry, Map<CallInstruction, Accessor> accessors) {
        for (BasicBlock b : blocks) {
            List<BytecodeInstruction> instrs = b.getInstructions();
            int idx = instrs.indexOf(call);
            if (idx < 0) continue;
            Object[] in = entry.get(b);
            if (in == null) return null;                 // unreachable block
            Object[] st = simulate(b, in, idx, accessors);
            if (st == null) return null;
            int recv = st.length - call.getActualCount();
            if (recv < 0) return null;
            Object r = st[recv];
            return r instanceof RefPath ? (RefPath) r : null;
        }
        return null;
    }
}
