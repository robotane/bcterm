package fr.univreunion.bcterm.loader;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.Interpreter;
import org.objectweb.asm.tree.analysis.Value;

/**
 * Intra-procedural <em>must</em>-points-to for lambda / method-reference closures
 * (soundness audit item 1b). A functional-interface call such as {@code r.run()}
 * is, by Class Hierarchy Analysis, an open-world call to the body-less interface
 * method — which BCTerm models as a terminating sink. When the receiver is in fact
 * a closure built in the same method by {@code invokedynamic} (LambdaMetafactory),
 * the call really dispatches to the synthetic {@code lambda$X$N} body, which IS
 * analysable: failing to link them lets a divergent local lambda be proved
 * terminating (a false YES on {@code Runnable r = () -> while(true){}; r.run();}).
 *
 * <p>This pass tracks the closure's implementation-method identity as it flows
 * through the operand stack and locals (loads, stores, dups, control-flow merges),
 * exactly as ASM's dataflow {@link Analyzer} would track any abstract value. It is
 * a {@code must} analysis: a call site is linked only when the receiver carries a
 * <em>single, unambiguous</em> implementation method on every path reaching it; a
 * merge of two different closures (or of a closure with an unknown value) yields
 * "unknown", and the caller then falls back to the sound CHA over-approximation.
 *
 * <p>Scope: the closure must be created and invoked within one method body (the
 * dominant pattern). A closure that escapes — stored to a field, returned, passed
 * to another method — loses its identity here; the sound CHA fallback (every
 * registered lambda body implementing that SAM) covers it instead.
 */
final class LambdaLinks {

    private LambdaLinks() { }

    /** The implementation method a closure wraps: an in-program {@code lambda$X$N} or a method reference. */
    static final class ImplRef {
        final String ownerInternal;   // e.g. fr/univreunion/bcterm/examples/LambdaDiverge
        final String name;            // e.g. lambda$go$0
        final String jvmDesc;         // e.g. ()V

        ImplRef(String ownerInternal, String name, String jvmDesc) {
            this.ownerInternal = ownerInternal;
            this.name = name;
            this.jvmDesc = jvmDesc;
        }

        @Override public boolean equals(Object o) {
            if (!(o instanceof ImplRef)) return false;
            ImplRef r = (ImplRef) o;
            return ownerInternal.equals(r.ownerInternal) && name.equals(r.name) && jvmDesc.equals(r.jvmDesc);
        }
        @Override public int hashCode() {
            return (ownerInternal.hashCode() * 31 + name.hashCode()) * 31 + jvmDesc.hashCode();
        }
    }

    /**
     * For each functional-interface call site whose receiver is an unambiguous local
     * closure, the implementation method it dispatches to. Keyed by the invoke
     * instruction node (identity). Best-effort: a method whose frames cannot be
     * computed yields an empty map (sound — every site falls back to CHA).
     */
    static Map<AbstractInsnNode, ImplRef> analyze(MethodNode mn, String ownerInternal) {
        Map<AbstractInsnNode, ImplRef> links = new IdentityHashMap<>();
        Frame<LambdaValue>[] frames;
        try {
            frames = new Analyzer<>(new LambdaInterpreter()).analyze(ownerInternal, mn);
        } catch (AnalyzerException | RuntimeException e) {
            return links;   // no precise links; CHA fallback stays sound
        }
        AbstractInsnNode[] insns = mn.instructions.toArray();
        for (int i = 0; i < insns.length; i++) {
            AbstractInsnNode insn = insns[i];
            int op = insn.getOpcode();
            if (op != Opcodes.INVOKEVIRTUAL && op != Opcodes.INVOKEINTERFACE) continue;
            Frame<LambdaValue> frame = frames[i];
            if (frame == null) continue;                       // unreachable
            MethodInsnNode call = (MethodInsnNode) insn;
            int argsSize = 0;
            for (Type a : Type.getArgumentTypes(call.desc)) argsSize += a.getSize();
            int receiverIndex = frame.getStackSize() - argsSize - 1;   // receiver is deepest consumed
            if (receiverIndex < 0) continue;
            LambdaValue recv = frame.getStack(receiverIndex);
            if (recv != null && recv.impl != null) links.put(insn, recv.impl);
        }
        return links;
    }

    /** {@code true} iff this {@code invokedynamic} is bootstrapped by {@code LambdaMetafactory}. */
    static boolean isLambdaFactory(InvokeDynamicInsnNode indy) {
        return indy.bsm != null
                && "java/lang/invoke/LambdaMetafactory".equals(indy.bsm.getOwner());
    }

    /**
     * The closure's implementation-method handle, for a LambdaMetafactory call site.
     * Both {@code metafactory} and {@code altMetafactory} carry it as the sole
     * {@link Handle} among the bootstrap arguments (index 1). Returns {@code null}
     * if absent (defensive).
     */
    static ImplRef implOf(InvokeDynamicInsnNode indy) {
        if (indy.bsmArgs == null) return null;
        for (Object arg : indy.bsmArgs) {
            if (arg instanceof Handle) {
                Handle h = (Handle) arg;
                return new ImplRef(h.getOwner(), h.getName(), h.getDesc());
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Abstract value + interpreter: a plain ASM dataflow value carrying an
    // optional closure identity. Sizing is delegated to BasicInterpreter (the
    // identity is irrelevant to operand widths); only invokedynamic mints a tag,
    // and only copyOperation/merge must preserve it (loads, stores, dups, joins).
    // -------------------------------------------------------------------------

    static final class LambdaValue implements Value {
        final int size;
        final ImplRef impl;   // null = not (provably) a single closure

        LambdaValue(int size, ImplRef impl) {
            this.size = size;
            this.impl = impl;
        }
        @Override public int getSize() { return size; }

        @Override public boolean equals(Object o) {
            if (!(o instanceof LambdaValue)) return false;
            LambdaValue v = (LambdaValue) o;
            return size == v.size && (impl == null ? v.impl == null : impl.equals(v.impl));
        }
        @Override public int hashCode() { return size * 31 + (impl == null ? 0 : impl.hashCode()); }
    }

    private static final class LambdaInterpreter extends Interpreter<LambdaValue> {
        private final BasicInterpreter bi = new BasicInterpreter();

        LambdaInterpreter() { super(Opcodes.ASM9); }

        private static LambdaValue wrap(BasicValue b) {
            return b == null ? null : new LambdaValue(b.getSize(), null);
        }

        @Override public LambdaValue newValue(Type type) { return wrap(bi.newValue(type)); }

        @Override public LambdaValue newOperation(AbstractInsnNode insn) throws AnalyzerException {
            return wrap(bi.newOperation(insn));
        }

        /** Loads, stores and dups must carry the closure tag along unchanged. */
        @Override public LambdaValue copyOperation(AbstractInsnNode insn, LambdaValue value) {
            return value;
        }

        @Override public LambdaValue unaryOperation(AbstractInsnNode insn, LambdaValue value)
                throws AnalyzerException {
            return wrap(bi.unaryOperation(insn, BasicValue.UNINITIALIZED_VALUE));
        }

        @Override public LambdaValue binaryOperation(AbstractInsnNode insn, LambdaValue v1, LambdaValue v2)
                throws AnalyzerException {
            return wrap(bi.binaryOperation(insn, BasicValue.UNINITIALIZED_VALUE, BasicValue.UNINITIALIZED_VALUE));
        }

        @Override public LambdaValue ternaryOperation(
                AbstractInsnNode insn, LambdaValue v1, LambdaValue v2, LambdaValue v3) {
            return null;   // array stores produce no value
        }

        @Override public LambdaValue naryOperation(AbstractInsnNode insn, List<? extends LambdaValue> values)
                throws AnalyzerException {
            if (insn instanceof InvokeDynamicInsnNode) {
                InvokeDynamicInsnNode indy = (InvokeDynamicInsnNode) insn;
                if (isLambdaFactory(indy)) {
                    ImplRef impl = implOf(indy);
                    int size = Type.getReturnType(indy.desc).getSize();   // the closure (a reference): 1
                    return new LambdaValue(size, impl);
                }
            }
            // Other invokes / multianewarray: size from the descriptor, no tag.
            return wrap(bi.naryOperation(insn, java.util.Collections.<BasicValue>emptyList()));
        }

        @Override public void returnOperation(AbstractInsnNode insn, LambdaValue value, LambdaValue expected) { }

        @Override public LambdaValue merge(LambdaValue v, LambdaValue w) {
            if (v.equals(w)) return v;
            // Same operand width but a different (or unknown) closure: collapse to
            // "unknown" so a merge point never claims a single dispatch target.
            ImplRef merged = (v.impl != null && v.impl.equals(w.impl)) ? v.impl : null;
            LambdaValue r = new LambdaValue(Math.min(v.size, w.size), merged);
            return r.equals(v) ? v : r;
        }
    }
}
