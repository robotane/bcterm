package fr.univreunion.bcterm.jvm.loader;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import fr.univreunion.bcterm.jvm.instruction.AddInstruction;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.CallInstruction;
import fr.univreunion.bcterm.jvm.instruction.ConstInstruction;
import fr.univreunion.bcterm.jvm.instruction.DupInstruction;
import fr.univreunion.bcterm.jvm.instruction.GetFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfCmpInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import fr.univreunion.bcterm.jvm.instruction.NewInstruction;
import fr.univreunion.bcterm.jvm.instruction.PutFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.StoreInstruction;
import fr.univreunion.bcterm.jvm.state.IntegerValue;
import fr.univreunion.bcterm.jvm.state.Value;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Program;

/**
 * Reads a compiled Java .class file and builds a BCTerm {@link Program}.
 *
 * <h3>Supported JVM opcodes</h3>
 * <ul>
 *   <li>aload/iload/astore/istore (all variants)</li>
 *   <li>aconst_null, iconst_*, bipush, sipush, ldc (integer constants only)</li>
 *   <li>new, dup</li>
 *   <li>getfield, putfield</li>
 *   <li>iadd</li>
 *   <li>ifnull, ifnonnull, ifeq, ifne, goto</li>
 *   <li>invokevirtual, invokespecial, invokestatic, invokeinterface</li>
 *   <li>return variants (terminal — no BCTerm instruction emitted)</li>
 * </ul>
 * Unsupported opcodes are silently skipped.
 *
 * <h3>CFG construction and conditional branches</h3>
 * BCTerm encodes a conditional test (e.g. {@code ifnull}) as the <em>first</em>
 * instruction of each successor block rather than as an explicit branch instruction.
 * Given JVM bytecode:
 * <pre>
 *   ALOAD 2
 *   IFNULL null_exit      // if null → null_exit, else fall through
 *   ... non-null code ...
 * null_exit:
 *   ... null code ...
 * </pre>
 * the importer produces:
 * <ul>
 *   <li>Block A : [load 2]  →  successors: {Block_null, Block_nonnull}</li>
 *   <li>Block_null    : [<b>ifeq null</b>, ...null code...]</li>
 *   <li>Block_nonnull : [<b>ifne null</b>, ...non-null code...]</li>
 * </ul>
 */
public final class ClassFileImporter {

    private static final Logger logger = Logger.getLogger(ClassFileImporter.class.getName());

    private ClassFileImporter() {}

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /** Imports a single .class file. The program name is the simple class name. */
    public static Program fromFile(File classFile) throws IOException {
        String fileName = classFile.getName();
        String programName = fileName.endsWith(".class")
                ? fileName.substring(0, fileName.length() - 6)
                : fileName;
        try (InputStream is = new FileInputStream(classFile)) {
            return fromStream(programName, is);
        }
    }

    /** Imports from a raw byte array (e.g. obtained from the classloader). */
    public static Program fromBytes(String programName, byte[] classBytes) throws IOException {
        return fromStream(programName, new java.io.ByteArrayInputStream(classBytes));
    }

    /** Imports from an {@link InputStream} of .class content. */
    public static Program fromStream(String programName, InputStream is) throws IOException {
        ClassNode cn = new ClassNode();
        new ClassReader(is).accept(cn, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

        String simpleName = simpleClassName(cn.name);
        String name = (programName == null || programName.isEmpty()) ? simpleName : programName;
        Program program = new Program(name);

        for (MethodNode mn : cn.methods) {
            importMethod(mn, simpleName, program);
        }
        return program;
    }

    // -------------------------------------------------------------------------
    // Method import
    // -------------------------------------------------------------------------

    private static void importMethod(MethodNode mn, String className, Program program) {
        if ((mn.access & Opcodes.ACC_ABSTRACT) != 0) return;
        if ((mn.access & Opcodes.ACC_NATIVE) != 0) return;
        if (mn.instructions.size() == 0) return;
        try {
            CFG cfg = buildCFG(mn, className, program);
            if (cfg != null && !cfg.getBlocks().isEmpty()) {
                program.addMethod(mn.name, buildSignature(mn.desc), cfg);
            }
        } catch (Exception e) {
            logger.warning("Skipping method " + mn.name + mn.desc + " — " + e.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // CFG construction — five phases
    // -------------------------------------------------------------------------

    private static CFG buildCFG(MethodNode mn, String className, Program program) {

        // ----------------------------------------------------------
        // Phase 1 : identify all labels that are jump targets
        // ----------------------------------------------------------
        IdentityHashMap<LabelNode, Boolean> jumpTargets = new IdentityHashMap<>();
        for (AbstractInsnNode insn : mn.instructions) {
            if (insn instanceof JumpInsnNode) {
                jumpTargets.put(((JumpInsnNode) insn).label, Boolean.TRUE);
            }
        }

        // ----------------------------------------------------------
        // Phase 2 : partition instruction stream into raw blocks
        //
        // A new raw block starts:
        //   • at instruction 0
        //   • at any label that is a jump target
        //   • after any branch or return instruction
        // ----------------------------------------------------------
        List<List<AbstractInsnNode>> rawBlocks = new ArrayList<>();
        IdentityHashMap<LabelNode, Integer> labelToIdx = new IdentityHashMap<>();

        List<AbstractInsnNode> current = new ArrayList<>();
        rawBlocks.add(current);

        for (AbstractInsnNode insn : mn.instructions) {
            if (insn instanceof LineNumberNode || insn instanceof FrameNode) continue;

            if (insn instanceof LabelNode) {
                LabelNode label = (LabelNode) insn;
                if (jumpTargets.containsKey(label)) {
                    if (!current.isEmpty()) {
                        current = new ArrayList<>();
                        rawBlocks.add(current);
                    }
                    // Record the mapping label → index of the (possibly just-started) block
                    labelToIdx.put(label, rawBlocks.size() - 1);
                }
                continue;
            }

            // A method call starts a new block (matching the hand-built CFG convention
            // where each call is the first instruction of its block).
            // Exception: trivial super-constructor calls are filtered out later and must
            // not split the block (otherwise the preceding aload_0 receiver leaks onto
            // the abstract stack and corrupts the caller's state).
            boolean isTrivialSuperInit = (insn instanceof MethodInsnNode)
                    && "java/lang/Object".equals(((MethodInsnNode) insn).owner)
                    && "<init>".equals(((MethodInsnNode) insn).name);
            if (insn instanceof MethodInsnNode && !current.isEmpty() && !isTrivialSuperInit) {
                current = new ArrayList<>();
                rawBlocks.add(current);
            }

            current.add(insn);

            if (insn instanceof JumpInsnNode || isReturnOrThrow(insn)) {
                // End the current raw block; the next instruction starts a new one
                current = new ArrayList<>();
                rawBlocks.add(current);
            }
        }

        // Drop trailing empty blocks
        while (!rawBlocks.isEmpty() && rawBlocks.get(rawBlocks.size() - 1).isEmpty()) {
            rawBlocks.remove(rawBlocks.size() - 1);
        }
        if (rawBlocks.isEmpty()) return null;

        // ----------------------------------------------------------
        // Phase 3 : analyse branches — compute edges and condition prefixes
        //
        // BCTerm does not have an explicit branch instruction.  Instead, a
        // conditional test appears as the *first instruction* of each successor
        // block:
        //   IFNULL target  →  target block gets IfEqOfTypeInstruction(NULL)
        //                     fall-through block gets IfNeOfTypeInstruction(NULL)
        //
        // If a block is targeted by more than one branch with different
        // conditions, we cannot assign a unique prefix — we mark it ambiguous
        // and emit no prefix (the block runs unconditionally from every path).
        // ----------------------------------------------------------
        BytecodeInstruction[] prefix   = new BytecodeInstruction[rawBlocks.size()];
        boolean[]             ambiguous = new boolean[rawBlocks.size()];
        Map<Integer, List<Integer>> cfgEdges = new LinkedHashMap<>();

        for (int i = 0; i < rawBlocks.size(); i++) {
            List<AbstractInsnNode> raw = rawBlocks.get(i);
            if (raw.isEmpty()) continue;

            AbstractInsnNode last = raw.get(raw.size() - 1);
            if (!(last instanceof JumpInsnNode)) {
                // Sequential fall-through or return
                if (!isReturnOrThrow(last) && i + 1 < rawBlocks.size()) {
                    addEdge(cfgEdges, i, i + 1);
                }
                continue;
            }

            JumpInsnNode jump = (JumpInsnNode) last;
            int targetIdx    = labelToIdx.getOrDefault(jump.label, -1);
            int fallIdx      = (i + 1 < rawBlocks.size()) ? i + 1 : -1;
            int opcode       = last.getOpcode();

            switch (opcode) {
                case Opcodes.GOTO:
                    if (targetIdx >= 0) addEdge(cfgEdges, i, targetIdx);
                    break;

                case Opcodes.IFNULL:
                    connectConditional(cfgEdges, prefix, ambiguous,
                            i, targetIdx, fallIdx,
                            new IfEqOfTypeInstruction(Value.NULL),
                            new IfNeOfTypeInstruction(Value.NULL));
                    break;

                case Opcodes.IFNONNULL:
                    connectConditional(cfgEdges, prefix, ambiguous,
                            i, targetIdx, fallIdx,
                            new IfNeOfTypeInstruction(Value.NULL),
                            new IfEqOfTypeInstruction(Value.NULL));
                    break;

                case Opcodes.IFEQ:
                    connectConditional(cfgEdges, prefix, ambiguous,
                            i, targetIdx, fallIdx,
                            new IfEqOfTypeInstruction(new IntegerValue(0)),
                            new IfNeOfTypeInstruction(new IntegerValue(0)));
                    break;

                case Opcodes.IFNE:
                    connectConditional(cfgEdges, prefix, ambiguous,
                            i, targetIdx, fallIdx,
                            new IfNeOfTypeInstruction(new IntegerValue(0)),
                            new IfEqOfTypeInstruction(new IntegerValue(0)));
                    break;

                case Opcodes.IF_ICMPEQ:
                    connectConditional(cfgEdges, prefix, ambiguous,
                            i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.EQ),
                            new IfCmpInstruction(IfCmpInstruction.Op.NE));
                    break;
                case Opcodes.IF_ICMPNE:
                    connectConditional(cfgEdges, prefix, ambiguous,
                            i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.NE),
                            new IfCmpInstruction(IfCmpInstruction.Op.EQ));
                    break;
                case Opcodes.IF_ICMPLT:
                    connectConditional(cfgEdges, prefix, ambiguous,
                            i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.LT),
                            new IfCmpInstruction(IfCmpInstruction.Op.GE));
                    break;
                case Opcodes.IF_ICMPGE:
                    connectConditional(cfgEdges, prefix, ambiguous,
                            i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.GE),
                            new IfCmpInstruction(IfCmpInstruction.Op.LT));
                    break;
                case Opcodes.IF_ICMPGT:
                    connectConditional(cfgEdges, prefix, ambiguous,
                            i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.GT),
                            new IfCmpInstruction(IfCmpInstruction.Op.LE));
                    break;
                case Opcodes.IF_ICMPLE:
                    connectConditional(cfgEdges, prefix, ambiguous,
                            i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.LE),
                            new IfCmpInstruction(IfCmpInstruction.Op.GT));
                    break;

                default:
                    logger.fine("Conditional opcode " + opcode + " treated as GOTO");
                    if (targetIdx >= 0) addEdge(cfgEdges, i, targetIdx);
                    if (fallIdx >= 0)   addEdge(cfgEdges, i, fallIdx);
                    break;
            }
        }

        // ----------------------------------------------------------
        // Phase 4 : translate raw ASM instructions → BCTerm BasicBlocks
        // ----------------------------------------------------------
        CFG cfg = new CFG();
        Map<Integer, BasicBlock> idxToBlock = new LinkedHashMap<>();

        for (int i = 0; i < rawBlocks.size(); i++) {
            List<AbstractInsnNode> raw = rawBlocks.get(i);
            List<BytecodeInstruction> bcInstrs = new ArrayList<>();

            // Prepend condition guard when unambiguously assigned
            if (!ambiguous[i] && prefix[i] != null) {
                bcInstrs.add(prefix[i]);
            }

            for (int j = 0; j < raw.size(); j++) {
                AbstractInsnNode insn = raw.get(j);
                // The branch terminator and return are structural — no BCTerm instruction
                boolean isTerminator = (j == raw.size() - 1)
                        && (insn instanceof JumpInsnNode || isReturnOrThrow(insn));
                if (isTerminator) continue;
                if (isReturnOrThrow(insn)) continue;

                // Skip the aload_0 that immediately precedes a filtered Object.<init>() call.
                // That load is the receiver for super() and must not be left on the stack.
                if (insn.getOpcode() == Opcodes.ALOAD && ((VarInsnNode) insn).var == 0
                        && j + 1 < raw.size()) {
                    AbstractInsnNode next = raw.get(j + 1);
                    if (next instanceof MethodInsnNode) {
                        MethodInsnNode superInit = (MethodInsnNode) next;
                        if ("java/lang/Object".equals(superInit.owner) && "<init>".equals(superInit.name)) {
                            j++; // skip both the aload_0 and the invokespecial
                            continue;
                        }
                    }
                }

                BytecodeInstruction translated = translate(insn, program);
                if (translated != null) bcInstrs.add(translated);
            }

            if (!bcInstrs.isEmpty()) {
                BasicBlock bb = new BasicBlock(i + 1, bcInstrs);
                cfg.addBlock(bb);
                idxToBlock.put(i, bb);
            }
        }

        // A method whose entire body was filtered (e.g. a synthetic default
        // constructor consisting of only super() + return) still needs to be
        // callable from elsewhere in the program. Emit a single empty block so
        // the method has a start block and can be looked up by name.
        if (cfg.getBlocks().isEmpty()) {
            cfg.addBlock(new BasicBlock(1, new ArrayList<>()));
        }

        // ----------------------------------------------------------
        // Phase 5 : wire CFG edges
        // ----------------------------------------------------------
        for (Map.Entry<Integer, List<Integer>> entry : cfgEdges.entrySet()) {
            BasicBlock from = idxToBlock.get(entry.getKey());
            if (from == null) continue;
            for (int succIdx : entry.getValue()) {
                BasicBlock to = idxToBlock.get(succIdx);
                if (to != null) cfg.addEdge(from, to);
            }
        }

        // ----------------------------------------------------------
        // Phase 6 : normalize condition-prefixed join blocks.
        //
        // The worklist analyzer requires that any block whose first instruction
        // is a condition guard (IfEq/IfNeOfType) has exactly one predecessor —
        // the conditional source provides the stack value that the guard pops.
        // When a successor block of a conditional branch is also reached via a
        // fall-through path, the two predecessor states have different stack
        // heights and the join crashes.
        //
        // Fix: for each such join block, splice a "bridge" block between the
        // conditional predecessor and the join. The bridge carries the prefix;
        // the join becomes prefix-less.
        // ----------------------------------------------------------
        normalizePrefixedJoins(cfg);

        return cfg;
    }

    // -------------------------------------------------------------------------
    // Phase 6 helper — split prefix off multi-predecessor join blocks.
    // -------------------------------------------------------------------------

    private static void normalizePrefixedJoins(CFG cfg) {
        int nextId = 0;
        for (BasicBlock b : cfg.getBlocks()) nextId = Math.max(nextId, b.getId());
        nextId++;

        List<BasicBlock> snapshot = new ArrayList<>(cfg.getBlocks());
        for (BasicBlock join : snapshot) {
            List<BytecodeInstruction> instrs = join.getInstructions();
            if (instrs.isEmpty()) continue;
            BytecodeInstruction first = instrs.get(0);
            if (!(first instanceof IfEqOfTypeInstruction) && !(first instanceof IfNeOfTypeInstruction)
                    && !(first instanceof IfCmpInstruction)) {
                continue;
            }

            List<BasicBlock> conditionalPreds = new ArrayList<>();
            List<BasicBlock> allPreds = new ArrayList<>();
            for (Map.Entry<BasicBlock, java.util.Set<BasicBlock>> e : cfg.getEdges().entrySet()) {
                if (e.getValue().contains(join)) {
                    allPreds.add(e.getKey());
                    // A conditional source is a predecessor with >1 successors
                    // (i.e. a branching block). Fall-through joins have exactly
                    // one successor.
                    if (e.getValue().size() > 1) conditionalPreds.add(e.getKey());
                }
            }
            if (allPreds.size() <= 1) continue;
            if (conditionalPreds.isEmpty()) continue;

            instrs.remove(0);

            for (BasicBlock condPred : conditionalPreds) {
                List<BytecodeInstruction> bridgeInstrs = new ArrayList<>();
                bridgeInstrs.add(first);
                BasicBlock bridge = new BasicBlock(nextId++, bridgeInstrs);
                cfg.addBlock(bridge);

                Set<BasicBlock> succs = cfg.getEdges().get(condPred);
                succs.remove(join);
                succs.add(bridge);
                cfg.addEdge(bridge, join);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Helpers — CFG wiring
    // -------------------------------------------------------------------------

    /**
     * Records two edges for a conditional branch and assigns condition prefixes
     * to the target and fall-through blocks.
     *
     * @param condTarget  prefix for the jump-target block   (e.g. ifeq for IFNULL)
     * @param condFall    prefix for the fall-through block  (e.g. ifne for IFNULL)
     */
    private static void connectConditional(
            Map<Integer, List<Integer>> edges,
            BytecodeInstruction[] prefix, boolean[] ambiguous,
            int from, int targetIdx, int fallIdx,
            BytecodeInstruction condTarget, BytecodeInstruction condFall) {

        if (targetIdx >= 0) {
            assignPrefix(prefix, ambiguous, targetIdx, condTarget);
            addEdge(edges, from, targetIdx);
        }
        if (fallIdx >= 0) {
            assignPrefix(prefix, ambiguous, fallIdx, condFall);
            addEdge(edges, from, fallIdx);
        }
    }

    /** Assigns a condition prefix to a block; marks it ambiguous on conflict. */
    private static void assignPrefix(BytecodeInstruction[] prefix, boolean[] ambiguous,
                                     int idx, BytecodeInstruction cond) {
        if (ambiguous[idx]) return;
        if (prefix[idx] == null) {
            prefix[idx] = cond;
        } else {
            // Two different conditions point to the same block — cannot assign a unique guard
            ambiguous[idx] = true;
            prefix[idx] = null;
        }
    }

    private static void addEdge(Map<Integer, List<Integer>> edges, int from, int to) {
        edges.computeIfAbsent(from, k -> new ArrayList<>()).add(to);
    }

    // -------------------------------------------------------------------------
    // Opcode translation
    // -------------------------------------------------------------------------

    private static BytecodeInstruction translate(AbstractInsnNode insn, Program program) {
        int op = insn.getOpcode();
        switch (op) {

            // --- Load local variable ---
            case Opcodes.ILOAD: case Opcodes.LLOAD: case Opcodes.FLOAD:
            case Opcodes.DLOAD: case Opcodes.ALOAD:
                return new LoadInstruction(((VarInsnNode) insn).var);

            // --- Store local variable ---
            case Opcodes.ISTORE: case Opcodes.LSTORE: case Opcodes.FSTORE:
            case Opcodes.DSTORE: case Opcodes.ASTORE:
                return new StoreInstruction(((VarInsnNode) insn).var);

            // --- Constants ---
            case Opcodes.ACONST_NULL:  return new ConstInstruction();
            case Opcodes.ICONST_M1:    return new ConstInstruction(-1);
            case Opcodes.ICONST_0:     return new ConstInstruction(0);
            case Opcodes.ICONST_1:     return new ConstInstruction(1);
            case Opcodes.ICONST_2:     return new ConstInstruction(2);
            case Opcodes.ICONST_3:     return new ConstInstruction(3);
            case Opcodes.ICONST_4:     return new ConstInstruction(4);
            case Opcodes.ICONST_5:     return new ConstInstruction(5);
            case Opcodes.BIPUSH:
            case Opcodes.SIPUSH:       return new ConstInstruction(((IntInsnNode) insn).operand);
            case Opcodes.LDC: {
                Object cst = ((LdcInsnNode) insn).cst;
                if (cst instanceof Integer) return new ConstInstruction((Integer) cst);
                // Float/Long/Double/String/Class constants are not in BCTerm's model
                return null;
            }

            // --- Object creation ---
            case Opcodes.NEW:
                return new NewInstruction(simpleClassName(((TypeInsnNode) insn).desc));
            case Opcodes.DUP:
                return new DupInstruction();

            // --- Field access ---
            case Opcodes.GETFIELD: {
                FieldInsnNode f = (FieldInsnNode) insn;
                return new GetFieldInstruction(f.name, typeDescToSimple(f.desc));
            }
            case Opcodes.PUTFIELD:
                return new PutFieldInstruction(((FieldInsnNode) insn).name);

            // --- Arithmetic ---
            case Opcodes.IADD: case Opcodes.LADD:
            case Opcodes.FADD: case Opcodes.DADD:
                return new AddInstruction();

            // --- Method calls ---
            case Opcodes.INVOKEVIRTUAL:
            case Opcodes.INVOKESPECIAL:
            case Opcodes.INVOKESTATIC:
            case Opcodes.INVOKEINTERFACE: {
                MethodInsnNode m = (MethodInsnNode) insn;
                // Skip trivial super-constructor call: always a no-op from BCTerm's perspective
                if ("java/lang/Object".equals(m.owner) && "<init>".equals(m.name)) return null;
                String callStr = simpleClassName(m.owner) + "." + m.name + buildSignature(m.desc);
                CallInstruction ci = new CallInstruction(callStr);
                ci.setProgram(program);
                return ci;
            }

            default:
                if (op >= 0) logger.fine("Skipping unsupported opcode " + op);
                return null;
        }
    }

    private static boolean isReturnOrThrow(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        return op == Opcodes.RETURN  || op == Opcodes.ARETURN || op == Opcodes.IRETURN
            || op == Opcodes.LRETURN || op == Opcodes.FRETURN || op == Opcodes.DRETURN
            || op == Opcodes.ATHROW;
    }

    // -------------------------------------------------------------------------
    // Descriptor / name helpers
    // -------------------------------------------------------------------------

    /**
     * Converts a JVM method descriptor {@code (Ljava/util/List;I)V} to BCTerm
     * signature format {@code (List,int):void}.
     */
    static String buildSignature(String desc) {
        Type[] args = Type.getArgumentTypes(desc);
        Type   ret  = Type.getReturnType(desc);
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < args.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(typeToSimple(args[i]));
        }
        return sb.append("):").append(typeToSimple(ret)).toString();
    }

    /** Returns the simple (unqualified) class name from an internal JVM name. */
    static String simpleClassName(String internalName) {
        int slash = internalName.lastIndexOf('/');
        return slash >= 0 ? internalName.substring(slash + 1) : internalName;
    }

    private static String typeToSimple(Type t) {
        switch (t.getSort()) {
            case Type.VOID:    return "void";
            case Type.INT:     return "int";
            case Type.LONG:    return "long";
            case Type.FLOAT:   return "float";
            case Type.DOUBLE:  return "double";
            case Type.BOOLEAN: return "boolean";
            case Type.CHAR:    return "char";
            case Type.BYTE:    return "byte";
            case Type.SHORT:   return "short";
            case Type.OBJECT:  return simpleClassName(t.getInternalName());
            case Type.ARRAY:   return typeToSimple(t.getElementType()) + "[]";
            default:           return t.getDescriptor();
        }
    }

    private static String typeDescToSimple(String desc) {
        return typeToSimple(Type.getType(desc));
    }
}
