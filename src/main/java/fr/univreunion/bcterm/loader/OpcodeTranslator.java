package fr.univreunion.bcterm.loader;

import java.util.Set;
import java.util.logging.Logger;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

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
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.MulInstruction;
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.NewArrayInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueIntOpInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueUnaryInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
import fr.univreunion.bcterm.bytecode.ShlInstruction;
import fr.univreunion.bcterm.bytecode.ShrInstruction;
import fr.univreunion.bcterm.bytecode.StackShuffleInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.bytecode.SubInstruction;

/**
 * Per-opcode semantics of the import: decodes a single ASM instruction into its
 * BCTerm {@link BytecodeInstruction} model ({@link #translate}), resolves the
 * width-ambiguous stack opcodes from verifier frames ({@link #shuffleFor},
 * {@link #pop2For}), and answers the exception-model queries ({@link #canThrow},
 * {@link #handlerCatches}) that drive the exceptional CFG edges. Split out of
 * {@link ClassFileImporter} (pure code motion); the CFG shape itself is built by
 * {@link CfgBuilder}.
 */
final class OpcodeTranslator {

    private static final Logger logger = Logger.getLogger(ClassFileImporter.class.getName());

    private OpcodeTranslator() {}

    static BytecodeInstruction translate(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        switch (op) {
            case Opcodes.ILOAD: case Opcodes.LLOAD: case Opcodes.FLOAD:
            case Opcodes.DLOAD: case Opcodes.ALOAD:
                return new LoadInstruction(((VarInsnNode) insn).var);

            case Opcodes.ISTORE: case Opcodes.LSTORE: case Opcodes.FSTORE:
            case Opcodes.DSTORE: case Opcodes.ASTORE:
                return new StoreInstruction(((VarInsnNode) insn).var);

            case Opcodes.IINC: {
                IincInsnNode inc = (IincInsnNode) insn;
                return new IncInstruction(inc.var, inc.incr);
            }

            case Opcodes.ACONST_NULL: return new ConstInstruction();
            case Opcodes.ICONST_M1:   return new ConstInstruction(-1);
            case Opcodes.ICONST_0:    return new ConstInstruction(0);
            case Opcodes.ICONST_1:    return new ConstInstruction(1);
            case Opcodes.ICONST_2:    return new ConstInstruction(2);
            case Opcodes.ICONST_3:    return new ConstInstruction(3);
            case Opcodes.ICONST_4:    return new ConstInstruction(4);
            case Opcodes.ICONST_5:    return new ConstInstruction(5);
            // Long constants are integers under the no-wrap idealisation, so their
            // path length is the value itself (Def 24). Float/double constants have
            // no meaningful path length (IEEE rounding is not modelled), so they
            // push a free scalar — pinning them to a fixed value would be a false
            // equality (audit U2: e.g. modelling -1e9f as length 1 manufactures a
            // spurious decrease in `j = (int)(j - (-1e9f))`).
            case Opcodes.LCONST_0:    return new ConstInstruction(0);
            case Opcodes.LCONST_1:    return new ConstInstruction(1);
            case Opcodes.FCONST_0:
            case Opcodes.DCONST_0:
            case Opcodes.FCONST_1:
            case Opcodes.DCONST_1:
            case Opcodes.FCONST_2:    return ConstInstruction.free();
            case Opcodes.BIPUSH:
            case Opcodes.SIPUSH:      return new ConstInstruction(((IntInsnNode) insn).operand);
            case Opcodes.LDC: {
                Object cst = ((LdcInsnNode) insn).cst;
                if (cst instanceof Integer) return new ConstInstruction((Integer) cst);
                // A long literal is an integer value (no-wrap): push it as such.
                if (cst instanceof Long) return new ConstInstruction((int) (long) (Long) cst);
                // A float/double literal: no path length → push a free scalar.
                if (cst instanceof Float || cst instanceof Double) return ConstInstruction.free();
                // A String/Class constant: a non-null object reference, so `new`
                // (path length 1) is the correct leaf value. Keeps the stack depth
                // correct (the reference is pushed).
                return new NewInstruction("constant");
            }

            case Opcodes.NEW:
                return new NewInstruction(((TypeInsnNode) insn).desc);   // internal name (qualified identity, B.1)
            case Opcodes.DUP:
                return new DupInstruction();
            case Opcodes.POP:
                return new PopInstruction(1);
            // POP2 is width-ambiguous: form2 drops ONE category-2 value (a single
            // element in the abstract stack), form1 drops two category-1 values. It is
            // frame-resolved in the block builder (see pop2For), exactly like the
            // category-2-capable dup opcodes — not translated here. Modelling it as a
            // fixed two-slot pop over-popped a single long/double, desyncing the stack.

            // nop: no operand, no effect — a deliberate skip (added to isBenignNull
            // so it is not mis-reported as an unmodelled opcode).
            case Opcodes.NOP:
                return null;

            // ineg/lneg/fneg/dneg: unary numeric negation (pop 1, push 1).
            case Opcodes.INEG: case Opcodes.LNEG:
            case Opcodes.FNEG: case Opcodes.DNEG:
                return new NegInstruction();

            // Element-level operand-stack shuffles. swap and dup_x1 operate only on
            // category-1 values (JVM spec), so they are width-unambiguous and handled
            // here. The category-2-capable forms (dup2 / dup_x2 / dup2_x1 / dup2_x2)
            // are resolved from verifier frame sizes in Phase 4 (see shuffleFor).
            case Opcodes.SWAP:
                return new StackShuffleInstruction(StackShuffleInstruction.Kind.SWAP);
            case Opcodes.DUP_X1:
                return new StackShuffleInstruction(StackShuffleInstruction.Kind.DUP_X1);

            // tableswitch / lookupswitch — pop the int selector; the N-way branch is
            // wired in the CFG (Phase 1/2/3). Modelled as a 1-slot pop, like the if*
            // operand consumption.
            case Opcodes.TABLESWITCH:
            case Opcodes.LOOKUPSWITCH:
                return new PopInstruction(1);

            // monitorenter / monitorexit (synchronized): pop the lock reference; no
            // path-length effect on the rest of the frame. The exceptional monitorexit
            // on the synchronized region's implicit handler is wired by the try/catch
            // machinery like any other throwing region.
            case Opcodes.MONITORENTER:
            case Opcodes.MONITOREXIT:
                return new PopInstruction(1);

            case Opcodes.GETFIELD: {
                FieldInsnNode f = (FieldInsnNode) insn;
                return new GetFieldInstruction(f.name, fieldKind(f.desc));
            }
            case Opcodes.PUTFIELD:
                return new PutFieldInstruction(((FieldInsnNode) insn).name);

            case Opcodes.GETSTATIC: {
                FieldInsnNode f = (FieldInsnNode) insn;
                return new GetStaticInstruction("prim".equals(fieldKind(f.desc)), f.owner, f.name, f.desc);  // internal name (B.1)
            }
            case Opcodes.PUTSTATIC: {
                FieldInsnNode f = (FieldInsnNode) insn;
                return new PutStaticInstruction(f.owner, f.name);   // internal name (B.1)
            }

            // Arrays — Spoto-Mesnard-Payet TOPLAS 2010, footnote 2: an array's
            // path-length is its length.
            case Opcodes.ARRAYLENGTH:
                return new ArrayLengthInstruction();
            case Opcodes.NEWARRAY:        // primitive element array
            case Opcodes.ANEWARRAY:       // reference element array
                return new NewArrayInstruction(1);
            case Opcodes.MULTIANEWARRAY:
                return new NewArrayInstruction(((MultiANewArrayInsnNode) insn).dims);
            case Opcodes.IALOAD: case Opcodes.LALOAD: case Opcodes.FALOAD:
            case Opcodes.DALOAD: case Opcodes.BALOAD: case Opcodes.CALOAD:
            case Opcodes.SALOAD:
                return new ArrayLoadInstruction(false);
            case Opcodes.AALOAD:
                return new ArrayLoadInstruction(true);
            case Opcodes.IASTORE: case Opcodes.LASTORE: case Opcodes.FASTORE:
            case Opcodes.DASTORE: case Opcodes.BASTORE: case Opcodes.CASTORE:
            case Opcodes.SASTORE:
                return new ArrayStoreInstruction(false);
            case Opcodes.AASTORE:
                return new ArrayStoreInstruction(true);

            // checkcast / instanceof: net-zero stack effect (pop a reference, push
            // the same reference resp. a 0/1 int). Dropping them keeps the stack
            // depth consistent and is sound for path-length — see isBenignNull.
            case Opcodes.CHECKCAST:
            case Opcodes.INSTANCEOF:
                return null;

            // Integer and long arithmetic is exact (no-wrap idealisation), so it
            // maps to the path-length-precise denotations. Float/double arithmetic
            // does NOT — IEEE rounding breaks the integer denotation (audit U2:
            // modelling fsub as exact integer subtraction lets `j - (-1e9f)` look
            // like a decrease), so it is left a free result via the opaque op.
            case Opcodes.IADD: case Opcodes.LADD:
                return new AddInstruction();
            case Opcodes.ISUB: case Opcodes.LSUB:
                return new SubInstruction();
            case Opcodes.IMUL: case Opcodes.LMUL:
                return new MulInstruction();
            case Opcodes.IDIV: case Opcodes.LDIV:
                return new DivInstruction();
            case Opcodes.FADD: case Opcodes.DADD:
            case Opcodes.FSUB: case Opcodes.DSUB:
            case Opcodes.FMUL: case Opcodes.DMUL:
            case Opcodes.FDIV: case Opcodes.DDIV:
                return new OpaqueIntOpInstruction("fp");
            case Opcodes.ISHL: case Opcodes.LSHL:
                return new ShlInstruction();
            case Opcodes.ISHR: case Opcodes.LSHR:
                return new ShrInstruction();
            case Opcodes.IUSHR: case Opcodes.LUSHR:
                return new OpaqueIntOpInstruction("ushr");
            case Opcodes.IREM: case Opcodes.LREM:
            case Opcodes.FREM: case Opcodes.DREM:
                return new OpaqueIntOpInstruction("rem");
            case Opcodes.IAND: case Opcodes.LAND:
                return new OpaqueIntOpInstruction("and");
            case Opcodes.IOR: case Opcodes.LOR:
                return new OpaqueIntOpInstruction("or");
            case Opcodes.IXOR: case Opcodes.LXOR:
                return new OpaqueIntOpInstruction("xor");

            // lcmp / fcmpl / fcmpg / dcmpl / dcmpg: pop two category-2 numbers,
            // push the three-valued comparison result (-1 / 0 / 1). A finite,
            // path-length-free int, exactly like the opaque binary ops above.
            case Opcodes.LCMP:
            case Opcodes.FCMPL: case Opcodes.FCMPG:
            case Opcodes.DCMPL: case Opcodes.DCMPG:
                return new OpaqueIntOpInstruction("cmp");

            // Numeric conversions. i2l is the only exact, value-preserving one
            // (int → long widens within the no-wrap idealisation), so it is a sound
            // identity — like checkcast (see isBenignNull). Every other conversion
            // is opaque (audit U2): floating-point crossings have no path length,
            // and the narrowing integer casts l2i/i2b/i2c/i2s truncate (wrap), so
            // treating them as the identity is unsound (`(byte)(i - 256) == (byte)i`
            // would manufacture a spurious decrease). They leave the result free.
            case Opcodes.I2L:
                return null;
            case Opcodes.I2F: case Opcodes.I2D:
            case Opcodes.L2I: case Opcodes.L2F: case Opcodes.L2D:
            case Opcodes.F2I: case Opcodes.F2L: case Opcodes.F2D:
            case Opcodes.D2I: case Opcodes.D2L: case Opcodes.D2F:
            case Opcodes.I2B: case Opcodes.I2C: case Opcodes.I2S:
                return new OpaqueUnaryInstruction(mnemonic(op));

            case Opcodes.INVOKEVIRTUAL:
            case Opcodes.INVOKESPECIAL:
            case Opcodes.INVOKESTATIC:
            case Opcodes.INVOKEINTERFACE: {
                MethodInsnNode m = (MethodInsnNode) insn;
                // Object.<init>()V has no path-length effect but DOES consume its receiver
                // (one slot, no args). Modelling it as a no-op skip left a phantom reference
                // on the abstract stack for an UNPAIRED call — an explicit `new Object()`
                // compiles to `new/dup/invokespecial Object.<init>`, where the peephole below
                // does not fire — desyncing the stack and spuriously linking later operands
                // through transitive pair-sharing. Pop the receiver. (The common
                // `aload_0; invokespecial Object.<init>` super() form is cancelled as a
                // balanced push/pop pair earlier in the block builder, so it never reaches here.)
                if ("java/lang/Object".equals(m.owner) && "<init>".equals(m.name))
                    return new PopInstruction(1);
                String callStr = m.owner + "." + m.name + ClassFileImporter.buildSignature(m.desc);   // internal owner (B.1)
                boolean virtual = op == Opcodes.INVOKEVIRTUAL || op == Opcodes.INVOKEINTERFACE;
                return new CallInstruction(callStr, op == Opcodes.INVOKESTATIC, virtual);
            }

            case Opcodes.INVOKEDYNAMIC: {
                // invokedynamic builds a value from the captured operands — a lambda/
                // method-reference closure (LambdaMetafactory) or a concatenated string
                // (StringConcatFactory) — then TERMINATES; the functional-interface body
                // runs at its own later invocation, not here. Model it as a synthetic
                // static call carrying the call-site MethodType: it pops exactly the
                // captured args and pushes the result, which conservatively shares with
                // the reference actuals (the closure captures them — see applyCall). The
                // "$Indy" owner resolves to no loaded method, so it is an open-world
                // terminating call (no divergent clause), exactly like a library call.
                InvokeDynamicInsnNode indy = (InvokeDynamicInsnNode) insn;
                return new CallInstruction("$Indy." + indy.name + ClassFileImporter.buildSignature(indy.desc), true);
            }

            default:
                if (op >= 0) logger.fine("Skipping unsupported opcode " + op);
                return null;
        }
    }

    /** The dup opcodes whose category-1/category-2 form needs a verifier frame to resolve. */
    static boolean isAmbiguousDup(int op) {
        return op == Opcodes.DUP_X2 || op == Opcodes.DUP2
                || op == Opcodes.DUP2_X1 || op == Opcodes.DUP2_X2;
    }

    /**
     * Verifier frames (operand-stack value sizes) for {@code mn}, computed only when a
     * width-ambiguous opcode is present (a category-2-capable {@code dup*} or {@code pop2});
     * {@code null} otherwise or when the dataflow fails (then the opcode stays unmodelled →
     * UNKNOWN, which is sound). {@link BasicInterpreter} gives long/double a value of
     * {@link BasicValue#getSize() size} 2.
     */
    static Frame<BasicValue>[] computeFrames(MethodNode mn, String ownerInternal) {
        boolean needsFrame = false;
        for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            int op = insn.getOpcode();
            if (isAmbiguousDup(op) || op == Opcodes.POP2) { needsFrame = true; break; }
        }
        if (!needsFrame) return null;
        try {
            return new Analyzer<BasicValue>(new BasicInterpreter()).analyze(ownerInternal, mn);
        } catch (AnalyzerException e) {
            logger.fine("Frame analysis failed for " + mn.name + mn.desc
                    + " — dup2/dup_x2 left unsupported: " + e.getMessage());
            return null;
        }
    }

    /** The frame on entry to {@code insn} (its operand stack before execution), or {@code null}. */
    static Frame<BasicValue> frameBefore(Frame<BasicValue>[] frames, MethodNode mn,
            AbstractInsnNode insn) {
        if (frames == null) return null;
        int idx = mn.instructions.indexOf(insn);
        return idx >= 0 && idx < frames.length ? frames[idx] : null;
    }

    /**
     * Resolves an ambiguous dup opcode to its element-level shuffle, given the frame
     * before it. A category-2 (size-2) value is one element in the abstract stack, so
     * each JVM form collapses accordingly (e.g. {@code dup2} of a {@code long} is a plain
     * {@code dup}; {@code dup_x2} over a {@code long} is {@code dup_x1}). Returns
     * {@code null} when the frame is unavailable — the opcode is then left unsupported.
     */
    static BytecodeInstruction shuffleFor(int op, Frame<BasicValue> frame) {
        if (frame == null) return null;
        int sp = frame.getStackSize();
        int size1 = sp >= 1 ? frame.getStack(sp - 1).getSize() : 1;   // top value's category
        int size2 = sp >= 2 ? frame.getStack(sp - 2).getSize() : 1;   // the value below it
        switch (op) {
            case Opcodes.DUP_X2:
                // form2 (value below top is category-2) → dup_x1; form1 (three cat-1) → dup_x2
                return new StackShuffleInstruction(size2 == 2
                        ? StackShuffleInstruction.Kind.DUP_X1 : StackShuffleInstruction.Kind.DUP_X2);
            case Opcodes.DUP2:
                // form2 (top is category-2, one value) → plain dup; form1 (two cat-1) → dup2
                return size1 == 2 ? new DupInstruction()
                        : new StackShuffleInstruction(StackShuffleInstruction.Kind.DUP2);
            case Opcodes.DUP2_X1:
                // form2 (top is category-2) → dup_x1; form1 (three cat-1) → dup2_x1
                return new StackShuffleInstruction(size1 == 2
                        ? StackShuffleInstruction.Kind.DUP_X1 : StackShuffleInstruction.Kind.DUP2_X1);
            case Opcodes.DUP2_X2:
                if (size1 == 2) {
                    // top is category-2 (dup one value); bury under 1 (cat-2) or 2 (two cat-1)
                    return new StackShuffleInstruction(size2 == 2
                            ? StackShuffleInstruction.Kind.DUP_X1 : StackShuffleInstruction.Kind.DUP_X2);
                }
                // top two are category-1 (dup two values); bury under 1 (cat-2) or 2 (two cat-1)
                int size3 = sp >= 3 ? frame.getStack(sp - 3).getSize() : 1;
                return new StackShuffleInstruction(size3 == 2
                        ? StackShuffleInstruction.Kind.DUP2_X1 : StackShuffleInstruction.Kind.DUP2_X2);
            default:
                return null;
        }
    }

    /**
     * Resolves {@code pop2} to its element-level pop, given the frame before it. {@code pop2}
     * has two forms: form2 discards ONE category-2 value (a {@code long}/{@code double} — a
     * single element in the abstract stack, where a cat-2 value occupies one slot), form1
     * discards two category-1 values. Returns {@code null} when the frame is unavailable —
     * the opcode is then left unsupported (UNKNOWN), which is sound, rather than guessing a
     * width and risking an over- or under-pop.
     */
    static BytecodeInstruction pop2For(Frame<BasicValue> frame) {
        if (frame == null) return null;
        int sp = frame.getStackSize();
        int size1 = sp >= 1 ? frame.getStack(sp - 1).getSize() : 1;   // top value's category
        return new PopInstruction(size1 == 2 ? 1 : 2);
    }

    /**
     * Whether a {@code null} from {@link #translate} is a harmless skip rather than an
     * unmodelled opcode: {@code checkcast}/{@code instanceof} (net-zero on stack depth),
     * {@code nop}, and the value-preserving numeric conversions modelled as identity.
     * ({@code Object.<init>} is no longer skipped — it pops its receiver, see translate.)
     */
    static boolean isBenignNull(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        // checkcast (pop ref / push same ref) and instanceof (pop ref / push 0/1)
        // are net-zero on stack depth; dropping them keeps the model consistent and
        // is a sound over-approximation for path-length.
        if (op == Opcodes.CHECKCAST || op == Opcodes.INSTANCEOF) return true;
        // nop carries no effect — translate returns null by design, not a gap.
        if (op == Opcodes.NOP) return true;
        // Numeric conversions (i2l, l2i, …) are modelled as identity on the abstract
        // value (translate returns null) — a deliberate skip, not an opcode gap.
        switch (op) {
            case Opcodes.I2L: case Opcodes.I2F: case Opcodes.I2D:
            case Opcodes.L2I: case Opcodes.L2F: case Opcodes.L2D:
            case Opcodes.F2I: case Opcodes.F2L: case Opcodes.F2D:
            case Opcodes.D2I: case Opcodes.D2L: case Opcodes.D2F:
            case Opcodes.I2B: case Opcodes.I2C: case Opcodes.I2S:
                return true;
            default:
                break;
        }
        return false;
    }

    /** Readable mnemonic for an opcode (for the unsupported-opcode report). */
    static String mnemonic(int op) {
        switch (op) {
            case Opcodes.ARRAYLENGTH: return "arraylength";
            case Opcodes.NEWARRAY: return "newarray";
            case Opcodes.ANEWARRAY: return "anewarray";
            case Opcodes.MULTIANEWARRAY: return "multianewarray";
            case Opcodes.IALOAD: return "iaload";
            case Opcodes.LALOAD: return "laload";
            case Opcodes.FALOAD: return "faload";
            case Opcodes.DALOAD: return "daload";
            case Opcodes.AALOAD: return "aaload";
            case Opcodes.BALOAD: return "baload";
            case Opcodes.CALOAD: return "caload";
            case Opcodes.SALOAD: return "saload";
            case Opcodes.IASTORE: return "iastore";
            case Opcodes.LASTORE: return "lastore";
            case Opcodes.FASTORE: return "fastore";
            case Opcodes.DASTORE: return "dastore";
            case Opcodes.AASTORE: return "aastore";
            case Opcodes.BASTORE: return "bastore";
            case Opcodes.CASTORE: return "castore";
            case Opcodes.SASTORE: return "sastore";
            case Opcodes.CHECKCAST: return "checkcast";
            case Opcodes.INSTANCEOF: return "instanceof";
            case Opcodes.LDC: return "ldc";
            case Opcodes.GETSTATIC: return "getstatic";
            case Opcodes.PUTSTATIC: return "putstatic";
            case Opcodes.SWAP: return "swap";
            case Opcodes.DUP_X1: return "dup_x1";
            case Opcodes.DUP_X2: return "dup_x2";
            case Opcodes.DUP2: return "dup2";
            case Opcodes.DUP2_X1: return "dup2_x1";
            case Opcodes.DUP2_X2: return "dup2_x2";
            case Opcodes.INEG: return "ineg";
            case Opcodes.LNEG: return "lneg";
            case Opcodes.FNEG: return "fneg";
            case Opcodes.DNEG: return "dneg";
            case Opcodes.LCMP: return "lcmp";
            case Opcodes.FCMPL: return "fcmpl";
            case Opcodes.FCMPG: return "fcmpg";
            case Opcodes.DCMPL: return "dcmpl";
            case Opcodes.DCMPG: return "dcmpg";
            case Opcodes.MONITORENTER: return "monitorenter";
            case Opcodes.MONITOREXIT: return "monitorexit";
            case Opcodes.TABLESWITCH: return "tableswitch";
            case Opcodes.LOOKUPSWITCH: return "lookupswitch";
            case Opcodes.I2L: case Opcodes.I2F: case Opcodes.I2D:
            case Opcodes.L2I: case Opcodes.L2F: case Opcodes.L2D:
            case Opcodes.F2I: case Opcodes.F2L: case Opcodes.F2D:
            case Opcodes.D2I: case Opcodes.D2L: case Opcodes.D2F:
            case Opcodes.I2B: case Opcodes.I2C: case Opcodes.I2S:
                return "conv(" + op + ")";
            default: return "op" + op;
        }
    }

    /**
     * Whether an exception thrown by {@code insn} can be caught by a handler whose
     * declared catch type is {@code catchType} (an internal class name, or
     * {@code null} for a {@code finally} / catch-all). Drives the type-aware
     * exceptional-edge pruning (TOPLAS 2010 §5 {@code top_is_instance_of}): an
     * {@code if_icmp}-free {@code getfield} can only raise a {@code
     * NullPointerException}, so a {@code catch (IOException)} over it is unreachable
     * and its edge is spurious. Sound because a JVM built-in exception's ancestor
     * chain is fixed and fully known (all in {@code java.lang}/{@code java.io}, and
     * no user class can be inserted above it), so "this catch type catches it" is
     * decidable exactly. Conservative: instructions with an OPEN exception set
     * ({@code invoke*} — the callee may throw anything; {@code athrow} — the stack
     * top is any type; monitors — fuzzy) return {@code true} (never pruned).
     */
    static boolean handlerCatches(AbstractInsnNode insn, String catchType) {
        if (catchType == null) return true;                 // finally / catch-all
        Set<String> thrown = thrownExceptionTypes(insn);
        if (thrown == null) return true;                    // open exception set → keep
        return thrown.contains(catchType);                  // closed: caught iff catch type is an ancestor
    }

    /**
     * The ancestor-closed set of JVM exception types {@code insn} can raise (each
     * thrown type plus all its supertypes up to {@code Throwable}), or {@code null}
     * when the set is open (the caller must then never prune). A catch type catches
     * the instruction iff it is a member of this union of ancestor chains.
     */
    private static Set<String> thrownExceptionTypes(AbstractInsnNode insn) {
        switch (insn.getOpcode()) {
            case Opcodes.GETFIELD:
            case Opcodes.PUTFIELD:
            case Opcodes.ARRAYLENGTH:
                return runtimeChain("java/lang/NullPointerException");
            case Opcodes.IDIV: case Opcodes.LDIV:
            case Opcodes.IREM: case Opcodes.LREM:
                return runtimeChain("java/lang/ArithmeticException");
            case Opcodes.CHECKCAST:
                return runtimeChain("java/lang/ClassCastException");
            case Opcodes.NEWARRAY: case Opcodes.ANEWARRAY: case Opcodes.MULTIANEWARRAY:
                return runtimeChain("java/lang/NegativeArraySizeException");
            case Opcodes.IALOAD: case Opcodes.LALOAD: case Opcodes.FALOAD:
            case Opcodes.DALOAD: case Opcodes.AALOAD: case Opcodes.BALOAD:
            case Opcodes.CALOAD: case Opcodes.SALOAD:
                return runtimeChain("java/lang/NullPointerException",
                        "java/lang/ArrayIndexOutOfBoundsException", "java/lang/IndexOutOfBoundsException");
            case Opcodes.IASTORE: case Opcodes.LASTORE: case Opcodes.FASTORE:
            case Opcodes.DASTORE: case Opcodes.BASTORE: case Opcodes.CASTORE: case Opcodes.SASTORE:
                return runtimeChain("java/lang/NullPointerException",
                        "java/lang/ArrayIndexOutOfBoundsException", "java/lang/IndexOutOfBoundsException");
            case Opcodes.AASTORE:   // additionally ArrayStoreException
                return runtimeChain("java/lang/NullPointerException",
                        "java/lang/ArrayIndexOutOfBoundsException", "java/lang/IndexOutOfBoundsException",
                        "java/lang/ArrayStoreException");
            default:
                // invoke* (callee throws anything), athrow (any stack-top type),
                // monitorenter/exit (NPE + IllegalMonitorStateException, fuzzy): OPEN.
                return null;
        }
    }

    /** {@code specifics} plus the shared RuntimeException→Exception→Throwable tail. */
    private static Set<String> runtimeChain(String... specifics) {
        Set<String> s = new java.util.LinkedHashSet<String>();
        for (String c : specifics) s.add(c);
        s.add("java/lang/RuntimeException");
        s.add("java/lang/Exception");
        s.add("java/lang/Throwable");
        return s;
    }

    static boolean canThrow(AbstractInsnNode insn) {
        switch (insn.getOpcode()) {
            case Opcodes.GETFIELD:
            case Opcodes.PUTFIELD:
            case Opcodes.INVOKEVIRTUAL:
            case Opcodes.INVOKESPECIAL:
            case Opcodes.INVOKESTATIC:
            case Opcodes.INVOKEINTERFACE:
            case Opcodes.ATHROW:
            // Integer/long division and remainder raise ArithmeticException (/ by zero).
            // Float/double division does not (it yields Infinity/NaN).
            case Opcodes.IDIV: case Opcodes.LDIV:
            case Opcodes.IREM: case Opcodes.LREM:
            // checkcast raises ClassCastException.
            case Opcodes.CHECKCAST:
            // monitorenter / monitorexit raise NullPointerException (null lock) /
            // IllegalMonitorStateException.
            case Opcodes.MONITORENTER:
            case Opcodes.MONITOREXIT:
            // Array allocation raises NegativeArraySizeException.
            case Opcodes.NEWARRAY:
            case Opcodes.ANEWARRAY:
            case Opcodes.MULTIANEWARRAY:
            // Array accesses raise NullPointerException / ArrayIndexOutOfBounds.
            case Opcodes.ARRAYLENGTH:
            case Opcodes.IALOAD: case Opcodes.LALOAD: case Opcodes.FALOAD:
            case Opcodes.DALOAD: case Opcodes.AALOAD: case Opcodes.BALOAD:
            case Opcodes.CALOAD: case Opcodes.SALOAD:
            case Opcodes.IASTORE: case Opcodes.LASTORE: case Opcodes.FASTORE:
            case Opcodes.DASTORE: case Opcodes.AASTORE: case Opcodes.BASTORE:
            case Opcodes.CASTORE: case Opcodes.SASTORE:
                return true;
            default:
                return false;
        }
    }

    /** Field discriminator used by {@link GetFieldInstruction}: {@code "prim"} or {@code "ref"}. */
    private static String fieldKind(String desc) {
        String simple = ClassFileImporter.typeToSimple(Type.getType(desc));
        switch (simple) {
            case "int": case "long": case "float": case "double":
            case "boolean": case "char": case "byte": case "short":
                return "prim";
            default:
                return simple;
        }
    }
}
