package fr.univreunion.bcterm.loader;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

import fr.univreunion.bcterm.analysis.nullness.BytecodeNonNullAnalysis;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.CatchInstruction;
import fr.univreunion.bcterm.bytecode.ConditionalOperand;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;

/**
 * Builds a method's BCTerm {@link CFG} from its ASM instruction stream — the
 * seven-phase construction (jump targets, raw-block partition, branch wiring
 * with condition prefixes, exceptional edges, translation to {@link BasicBlock}s,
 * edge wiring, join normalisation and null-pointer pruning). Split out of
 * {@link ClassFileImporter} (pure code motion); per-opcode decoding lives in
 * {@link OpcodeTranslator}.
 */
final class CfgBuilder {

    private static final Logger logger = Logger.getLogger(CfgBuilder.class.getName());

    private CfgBuilder() {}

    static CFG buildCFG(MethodNode mn, Set<String> unsupportedOps, String ownerInternal,
            Map<AbstractInsnNode, LambdaLinks.ImplRef> lambdaLinks) {

        // Resolve the category-1/category-2 form of the ambiguous dup opcodes
        // (dup2 / dup_x2 / dup2_x1 / dup2_x2) from the verifier frames — only when one
        // is present (the analysis is otherwise skipped). A long/double is one element
        // in the abstract stack, so each form collapses to an element-level shuffle
        // (see StackShuffleInstruction). If the frames cannot be computed, the opcode
        // stays unmodelled (marked unsupported → UNKNOWN), which is sound.
        Frame<BasicValue>[] frames = OpcodeTranslator.computeFrames(mn, ownerInternal);

        // Phase 1 — identify jump-target labels (and exception-handler labels, which
        // are block leaders too even though no jump instruction targets them)
        IdentityHashMap<LabelNode, Boolean> jumpTargets = findJumpTargets(mn);

        // Phase 2 — partition instruction stream into raw blocks
        IdentityHashMap<LabelNode, Integer> labelToIdx = new IdentityHashMap<>();
        // insnToRawBlock maps each ASM instruction to the raw-block index it lands in —
        // used to wire exceptional edges from a throwing instruction to its handler block.
        IdentityHashMap<AbstractInsnNode, Integer> insnToRawBlock = new IdentityHashMap<>();
        List<List<AbstractInsnNode>> rawBlocks =
                partitionRawBlocks(mn, jumpTargets, labelToIdx, insnToRawBlock);
        if (rawBlocks == null) return null;

        // Phase 3 — analyse branches: edges + condition prefixes
        BytecodeInstruction[] prefix = new BytecodeInstruction[rawBlocks.size()];
        boolean[] ambiguous = new boolean[rawBlocks.size()];
        // edgeGuards: per conditional edge (fromIdx → toIdx) the test it should carry.
        // Kept for EVERY conditional edge, even when prefix[to] is dropped as `ambiguous`
        // (two predecessors with different guards — short-circuit &&/||). Such a join
        // would otherwise leave each predecessor's operands unconsumed, giving the merge
        // inconsistent stack depths; Phase 5b splits a per-edge bridge carrying this
        // guard so every edge consumes its own operands.
        Map<Integer, Map<Integer, BytecodeInstruction>> edgeGuards = new LinkedHashMap<>();
        Map<Integer, List<Integer>> cfgEdges = new LinkedHashMap<>();
        analyseBranches(rawBlocks, labelToIdx, prefix, ambiguous, edgeGuards, cfgEdges);

        // Phase 3b — exceptional edges
        Set<Integer> handlerRawIdx =
                wireExceptionalEdges(mn, labelToIdx, insnToRawBlock, cfgEdges);

        // Phase 4 — translate raw ASM instructions to BCTerm BasicBlocks
        Map<Integer, BasicBlock> idxToBlock = new LinkedHashMap<>();
        CFG cfg = translateBlocks(mn, rawBlocks, frames, handlerRawIdx, ambiguous, prefix,
                cfgEdges, lambdaLinks, unsupportedOps, idxToBlock);

        // Phase 5 — wire CFG edges
        wireCfgEdges(cfg, cfgEdges, idxToBlock);

        // Phase 5b — split conflicting-guard conditional joins (short-circuit &&/||).
        // When a block is the conditional target of predecessors with DIFFERENT
        // guards, its prefix test was dropped (`ambiguous`), leaving each
        // predecessor's operands on the stack → the merge has inconsistent depths.
        // Restore balance: give each conditional edge its own bridge carrying that
        // edge's test, so every edge consumes its operands before the join.
        splitConflictingConditionalJoins(cfg, idxToBlock, edgeGuards, ambiguous, handlerRawIdx);

        // Phase 6 — normalize condition-prefixed join blocks
        normalizePrefixedJoins(cfg, idxToBlock, edgeGuards);

        // Phase 7 — null-pointer pruning
        pruneImpossibleCatchEdges(mn, cfg, idxToBlock, handlerRawIdx);

        return cfg;
    }

    /**
     * Phase 1 — the labels that start a basic block: every jump/switch target plus
     * every exception-handler entry (a leader even though no jump instruction targets
     * it).
     */
    private static IdentityHashMap<LabelNode, Boolean> findJumpTargets(MethodNode mn) {
        IdentityHashMap<LabelNode, Boolean> jumpTargets = new IdentityHashMap<>();
        for (AbstractInsnNode insn : mn.instructions) {
            if (insn instanceof JumpInsnNode) {
                jumpTargets.put(((JumpInsnNode) insn).label, Boolean.TRUE);
            } else if (isSwitch(insn)) {
                for (LabelNode lbl : switchLabels(insn)) jumpTargets.put(lbl, Boolean.TRUE);
            }
        }
        if (mn.tryCatchBlocks != null) {
            for (TryCatchBlockNode tcb : mn.tryCatchBlocks) {
                jumpTargets.put(tcb.handler, Boolean.TRUE);
            }
        }
        return jumpTargets;
    }

    /**
     * Phase 2 — partitions the instruction stream into raw blocks, filling
     * {@code labelToIdx} (leader label → block index) and {@code insnToRawBlock}
     * (instruction → block index). Returns the raw blocks, or {@code null} when the
     * method has no modellable instructions.
     */
    private static List<List<AbstractInsnNode>> partitionRawBlocks(MethodNode mn,
            IdentityHashMap<LabelNode, Boolean> jumpTargets,
            IdentityHashMap<LabelNode, Integer> labelToIdx,
            IdentityHashMap<AbstractInsnNode, Integer> insnToRawBlock) {
        List<List<AbstractInsnNode>> rawBlocks = new ArrayList<>();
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
                    labelToIdx.put(label, rawBlocks.size() - 1);
                }
                continue;
            }

            boolean isTrivialSuperInit = (insn instanceof MethodInsnNode)
                    && "java/lang/Object".equals(((MethodInsnNode) insn).owner)
                    && "<init>".equals(((MethodInsnNode) insn).name);
            // invokedynamic is modelled as a (synthetic) call too, so it must obey the
            // same one-call-per-block split as the invoke* opcodes.
            boolean isCallBoundary = (insn instanceof MethodInsnNode && !isTrivialSuperInit)
                    || insn instanceof InvokeDynamicInsnNode;
            if (isCallBoundary && !current.isEmpty()) {
                current = new ArrayList<>();
                rawBlocks.add(current);
            }

            current.add(insn);
            insnToRawBlock.put(insn, rawBlocks.size() - 1);

            if (insn instanceof JumpInsnNode || isReturnOrThrow(insn) || isSwitch(insn)) {
                current = new ArrayList<>();
                rawBlocks.add(current);
            }
        }

        while (!rawBlocks.isEmpty() && rawBlocks.get(rawBlocks.size() - 1).isEmpty()) {
            rawBlocks.remove(rawBlocks.size() - 1);
        }
        if (rawBlocks.isEmpty()) return null;
        return rawBlocks;
    }

    /**
     * Phase 3 — for each raw block, adds its outgoing CFG edges to {@code cfgEdges}
     * and records the condition prefix each conditional target/fall-through carries
     * ({@code prefix}/{@code ambiguous}/{@code edgeGuards}).
     */
    private static void analyseBranches(List<List<AbstractInsnNode>> rawBlocks,
            IdentityHashMap<LabelNode, Integer> labelToIdx,
            BytecodeInstruction[] prefix, boolean[] ambiguous,
            Map<Integer, Map<Integer, BytecodeInstruction>> edgeGuards,
            Map<Integer, List<Integer>> cfgEdges) {
        for (int i = 0; i < rawBlocks.size(); i++) {
            List<AbstractInsnNode> raw = rawBlocks.get(i);
            if (raw.isEmpty()) continue;

            AbstractInsnNode last = raw.get(raw.size() - 1);
            if (isSwitch(last)) {
                // A switch pops the int selector (modelled as a pop in translate) and
                // branches to one case label or the default — a multi-way GOTO. Edges
                // to every distinct target; the selector value is not tracked, so each
                // case is reachable (a sound over-approximation).
                for (LabelNode lbl : switchLabels(last)) {
                    int t = labelToIdx.getOrDefault(lbl, -1);
                    if (t >= 0) addEdge(cfgEdges, i, t);
                }
                continue;
            }
            if (!(last instanceof JumpInsnNode)) {
                if (!isReturnOrThrow(last) && i + 1 < rawBlocks.size()) {
                    addEdge(cfgEdges, i, i + 1);
                }
                continue;
            }

            JumpInsnNode jump = (JumpInsnNode) last;
            int targetIdx = labelToIdx.getOrDefault(jump.label, -1);
            int fallIdx = (i + 1 < rawBlocks.size()) ? i + 1 : -1;

            switch (last.getOpcode()) {
                case Opcodes.GOTO:
                    if (targetIdx >= 0) addEdge(cfgEdges, i, targetIdx);
                    break;
                case Opcodes.IFNULL:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfEqOfTypeInstruction(ConditionalOperand.NULL_REFERENCE),
                            new IfNeOfTypeInstruction(ConditionalOperand.NULL_REFERENCE));
                    break;
                case Opcodes.IFNONNULL:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfNeOfTypeInstruction(ConditionalOperand.NULL_REFERENCE),
                            new IfEqOfTypeInstruction(ConditionalOperand.NULL_REFERENCE));
                    break;
                case Opcodes.IFEQ:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfEqOfTypeInstruction(ConditionalOperand.INT_ZERO),
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_ZERO));
                    break;
                case Opcodes.IFNE:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_ZERO),
                            new IfEqOfTypeInstruction(ConditionalOperand.INT_ZERO));
                    break;
                case Opcodes.IF_ICMPEQ:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.EQ),
                            new IfCmpInstruction(IfCmpInstruction.Op.NE));
                    break;
                case Opcodes.IF_ICMPNE:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.NE),
                            new IfCmpInstruction(IfCmpInstruction.Op.EQ));
                    break;
                case Opcodes.IF_ICMPLT:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.LT),
                            new IfCmpInstruction(IfCmpInstruction.Op.GE));
                    break;
                case Opcodes.IF_ICMPGE:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.GE),
                            new IfCmpInstruction(IfCmpInstruction.Op.LT));
                    break;
                case Opcodes.IF_ICMPGT:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.GT),
                            new IfCmpInstruction(IfCmpInstruction.Op.LE));
                    break;
                case Opcodes.IF_ICMPLE:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.LE),
                            new IfCmpInstruction(IfCmpInstruction.Op.GT));
                    break;
                // Reference-identity compares pop two refs (like if_icmp). Reusing
                // IfCmpInstruction is stack-faithful (pop 2, type-agnostic in every
                // analysis) AND path-length-sound: EQ emits the equality SI=SI,
                // which holds because identity-equal references denote the SAME
                // object, hence equal path-length; NE emits nothing (neutral), sound
                // because distinct objects say nothing about their lengths. So the
                // equal edge carries EQ, the not-equal edge carries the neutral NE —
                // exactly the if_icmpeq/ne wiring. (Previously these fell through to
                // the GOTO default, which added both edges WITHOUT popping the two
                // operands → stack desync.)
                case Opcodes.IF_ACMPEQ:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.EQ),
                            new IfCmpInstruction(IfCmpInstruction.Op.NE));
                    break;
                case Opcodes.IF_ACMPNE:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfCmpInstruction(IfCmpInstruction.Op.NE),
                            new IfCmpInstruction(IfCmpInstruction.Op.EQ));
                    break;
                // Single-operand integer compare-to-zero. Stack-faithful 1-operand
                // pop. IFGT/IFLE additionally carry the strict-positive guard
                // ({@code i > 0} → path-length {@code ≥ 1}) onto the loop-continue
                // edge (INT_POSITIVE), which makes a down-counter rankable; the
                // complementary edge stays neutral. IFLT/IFGE remain neutral (their
                // {@code < 0}/{@code ≥ 0} bounds need the integer-sign handling not
                // yet modelled).
                case Opcodes.IFGT:   // taken edge: i > 0 ; fall edge: i ≤ 0
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_POSITIVE),
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_NONPOSITIVE));
                    break;
                case Opcodes.IFLE:   // taken edge: i ≤ 0 ; fall edge: i > 0
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_NONPOSITIVE),
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_POSITIVE));
                    break;
                case Opcodes.IFLT:
                case Opcodes.IFGE:
                    connectConditional(cfgEdges, prefix, ambiguous, edgeGuards, i, targetIdx, fallIdx,
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_ZERO),
                            new IfNeOfTypeInstruction(ConditionalOperand.INT_ZERO));
                    break;
                default:
                    // Only jsr/ret reach here now (every if* opcode is modelled
                    // above). jsr pushes a return address the abstraction cannot
                    // track, so the GOTO fall-back leaves the stack unmodelled —
                    // a known residual hole (C4), rare in modern bytecode.
                    logger.fine("Conditional opcode " + last.getOpcode() + " treated as GOTO");
                    if (targetIdx >= 0) addEdge(cfgEdges, i, targetIdx);
                    if (fallIdx >= 0) addEdge(cfgEdges, i, fallIdx);
                    break;
            }
        }
    }

    /**
     * Phase 3b — exceptional edges (TOPLAS 2010 §5). For every try/catch region,
     * each instruction inside it that can throw gets an edge to the handler block
     * (the article's {@code catch} entry). The handler's stack is reset to the single
     * exception slot by the prepended CatchInstruction (Phase 4). This makes a
     * catch-retry loop visible to termination analysis instead of dropping the
     * handler as dead code. A later null-pointer analysis prunes the edges of
     * instructions proven not to throw (the article's precision step). Returns the
     * set of raw-block indices that are handler entries.
     */
    private static Set<Integer> wireExceptionalEdges(MethodNode mn,
            IdentityHashMap<LabelNode, Integer> labelToIdx,
            IdentityHashMap<AbstractInsnNode, Integer> insnToRawBlock,
            Map<Integer, List<Integer>> cfgEdges) {
        Set<Integer> handlerRawIdx = new java.util.HashSet<>();
        if (mn.tryCatchBlocks != null) {
            for (TryCatchBlockNode tcb : mn.tryCatchBlocks) {
                Integer hIdx = labelToIdx.get(tcb.handler);
                if (hIdx == null) continue;
                handlerRawIdx.add(hIdx);
                for (AbstractInsnNode insn = tcb.start;
                        insn != null && insn != tcb.end; insn = insn.getNext()) {
                    if (!OpcodeTranslator.canThrow(insn)) continue;
                    // Type-aware pruning (TOPLAS §5): skip the edge when this catch
                    // type provably cannot catch any exception the instruction raises
                    // (e.g. a getfield's NPE vs catch (IOException)). Sound — see
                    // handlerCatches; open-typed instrs (invoke/athrow) keep the edge.
                    if (!OpcodeTranslator.handlerCatches(insn, tcb.type)) continue;
                    Integer src = insnToRawBlock.get(insn);
                    if (src != null && src.intValue() != hIdx.intValue()) {
                        addEdge(cfgEdges, src, hIdx);
                    }
                }
            }
        }
        return handlerRawIdx;
    }

    /**
     * Phase 4 — translates each raw block's ASM instructions into a BCTerm
     * {@link BasicBlock}, filling {@code idxToBlock} (raw-block index → block) and
     * appending any opcode it cannot model to {@code unsupportedOps}. Returns the
     * (still edge-less) CFG.
     */
    private static CFG translateBlocks(MethodNode mn, List<List<AbstractInsnNode>> rawBlocks,
            Frame<BasicValue>[] frames, Set<Integer> handlerRawIdx,
            boolean[] ambiguous, BytecodeInstruction[] prefix,
            Map<Integer, List<Integer>> cfgEdges,
            Map<AbstractInsnNode, LambdaLinks.ImplRef> lambdaLinks,
            Set<String> unsupportedOps, Map<Integer, BasicBlock> idxToBlock) {
        CFG cfg = new CFG();

        for (int i = 0; i < rawBlocks.size(); i++) {
            List<AbstractInsnNode> raw = rawBlocks.get(i);
            List<BytecodeInstruction> bcInstrs = new ArrayList<>();

            // A handler block begins with `catch`: it resets the operand stack to
            // the single exception slot (TOPLAS 2010 §5), keeping the locals.
            if (handlerRawIdx.contains(i)) {
                bcInstrs.add(new CatchInstruction());
            }

            if (!ambiguous[i] && prefix[i] != null) {
                bcInstrs.add(prefix[i]);
            }

            for (int j = 0; j < raw.size(); j++) {
                AbstractInsnNode insn = raw.get(j);
                boolean isTerminator = (j == raw.size() - 1)
                        && (insn instanceof JumpInsnNode || isReturnOrThrow(insn));
                if (isTerminator) continue;
                if (isReturnOrThrow(insn)) continue;

                // Skip the aload_0 + invokespecial Object.<init> pair.
                if (insn.getOpcode() == Opcodes.ALOAD && ((VarInsnNode) insn).var == 0
                        && j + 1 < raw.size()) {
                    AbstractInsnNode next = raw.get(j + 1);
                    if (next instanceof MethodInsnNode) {
                        MethodInsnNode superInit = (MethodInsnNode) next;
                        if ("java/lang/Object".equals(superInit.owner) && "<init>".equals(superInit.name)) {
                            j++;
                            continue;
                        }
                    }
                }

                int op = insn.getOpcode();
                BytecodeInstruction translated;
                if (OpcodeTranslator.isAmbiguousDup(op)) {
                    translated = OpcodeTranslator.shuffleFor(op,
                            OpcodeTranslator.frameBefore(frames, mn, insn));
                } else if (op == Opcodes.POP2) {
                    translated = OpcodeTranslator.pop2For(
                            OpcodeTranslator.frameBefore(frames, mn, insn));
                } else {
                    translated = OpcodeTranslator.translate(insn);
                }
                if (translated != null) {
                    // Pin a functional-interface call to the closure body its receiver
                    // provably holds (audit 1b), so the resolver emits one precise
                    // divergent edge into lambda$X$N instead of the CHA sink.
                    LambdaLinks.ImplRef impl = lambdaLinks.get(insn);
                    if (impl != null && translated instanceof CallInstruction) {
                        ((CallInstruction) translated).setLambdaImpl(
                                impl.ownerInternal, impl.name, ClassFileImporter.buildSignature(impl.jvmDesc));
                    }
                    bcInstrs.add(translated);
                } else if (insn.getOpcode() >= 0 && !OpcodeTranslator.isBenignNull(insn)) {
                    // A real opcode translate cannot model — record it so the method
                    // is marked unsupported rather than analysed on a corrupted model.
                    unsupportedOps.add(OpcodeTranslator.mnemonic(insn.getOpcode()));
                }
            }

            // A block with no path-length instruction is normally elided. But a block
            // that branches to ITSELF (an unconditional `goto` whose target is its own
            // leader — e.g. `4: goto 4`, or `while(true){}`) is an INFINITE LOOP: eliding
            // it silently drops the non-termination, unsoundly proving the method
            // terminating (A.<init> in the class-init example). Keep it as an empty
            // self-looping block so the identity self-loop survives (cTI reads b:-b as
            // non-terminating). A goto-only block has a single successor, so a self-edge
            // is its only edge — keeping it can never spuriously add a terminating path.
            boolean selfLoop = cfgEdges.containsKey(i) && cfgEdges.get(i).contains(i);
            if (!bcInstrs.isEmpty() || selfLoop) {
                BasicBlock bb = new BasicBlock(i + 1, bcInstrs);
                cfg.addBlock(bb);
                idxToBlock.put(i, bb);
            }
        }

        if (cfg.getBlocks().isEmpty()) {
            cfg.addBlock(new BasicBlock(1, new ArrayList<>()));
        }
        return cfg;
    }

    /** Phase 5 — wires the collected raw-block edges into {@code cfg}. */
    private static void wireCfgEdges(CFG cfg, Map<Integer, List<Integer>> cfgEdges,
            Map<Integer, BasicBlock> idxToBlock) {
        for (Map.Entry<Integer, List<Integer>> entry : cfgEdges.entrySet()) {
            BasicBlock from = idxToBlock.get(entry.getKey());
            if (from == null) continue;
            for (int succIdx : entry.getValue()) {
                BasicBlock to = idxToBlock.get(succIdx);
                if (to != null) cfg.addEdge(from, to);
            }
        }
    }

    /**
     * Phase 7 — null-pointer pruning (TOPLAS 2010 §5). Removes the exceptional edge of
     * any throwing instruction whose receiver is definitely non-null: it cannot raise a
     * NullPointerException, so its catch block is unreachable. This is what lets
     * Exc.main terminate (the article's result).
     */
    private static void pruneImpossibleCatchEdges(MethodNode mn, CFG cfg,
            Map<Integer, BasicBlock> idxToBlock, Set<Integer> handlerRawIdx) {
        if (!handlerRawIdx.isEmpty()) {
            java.util.Set<BasicBlock> handlerBlocks = new java.util.HashSet<BasicBlock>();
            for (Integer hi : handlerRawIdx) {
                BasicBlock hb = idxToBlock.get(hi);
                if (hb != null) handlerBlocks.add(hb);
            }
            boolean isStatic = (mn.access & Opcodes.ACC_STATIC) != 0;
            BytecodeNonNullAnalysis.pruneCatchEdges(cfg, handlerBlocks, 0, isStatic);
        }
    }

    /**
     * Restores operand-stack balance at conditional joins whose prefix test was
     * dropped because two predecessors carried different guards (short-circuit
     * {@code &&}/{@code ||} merges, e.g. {@code for (…; i<=n && it!=null; …)}). For
     * each such join the prefix was elided, so each conditional predecessor's
     * compare operands were never consumed and the edges reach the join at
     * different depths. We insert one bridge block per conditional edge carrying
     * that edge's own test (e.g. {@code if_icmpgt} on one edge, {@code ifeq null}
     * on the other), so every edge consumes its operands and the join is reached at
     * a single, consistent depth — the same edge-split {@link #normalizePrefixedJoins}
     * applies to surviving same-guard prefixes.
     */
    private static void splitConflictingConditionalJoins(
            CFG cfg, Map<Integer, BasicBlock> idxToBlock,
            Map<Integer, Map<Integer, BytecodeInstruction>> edgeGuards,
            boolean[] ambiguous, Set<Integer> handlerRawIdx) {
        int nextId = 0;
        for (BasicBlock b : cfg.getBlocks()) nextId = Math.max(nextId, b.getId());
        nextId++;

        for (Map.Entry<Integer, Map<Integer, BytecodeInstruction>> e : edgeGuards.entrySet()) {
            int toIdx = e.getKey();
            if (toIdx < 0 || toIdx >= ambiguous.length || !ambiguous[toIdx]) continue;
            // A handler entry resets the stack via CatchInstruction; its incoming
            // edges are exceptional, not the conditional operands — never bridge it.
            if (handlerRawIdx.contains(toIdx)) continue;
            BasicBlock join = idxToBlock.get(toIdx);
            if (join == null) continue;

            for (Map.Entry<Integer, BytecodeInstruction> ge : e.getValue().entrySet()) {
                BasicBlock pred = idxToBlock.get(ge.getKey());
                if (pred == null) continue;
                Set<BasicBlock> succs = cfg.getEdges().get(pred);
                if (succs == null || !succs.contains(join)) continue;

                List<BytecodeInstruction> bridgeInstrs = new ArrayList<>();
                bridgeInstrs.add(ge.getValue());
                BasicBlock bridge = new BasicBlock(nextId++, bridgeInstrs);
                cfg.addBlock(bridge);
                succs.remove(join);
                succs.add(bridge);
                cfg.addEdge(bridge, join);
            }
        }
    }

    /**
     * Phase 6 — for each join block that still carries a conditional prefix, drop
     * the prefix from the join and re-emit it on a per-edge bridge, so the compare
     * operands are consumed on the edge that pushed them and the join is reached at
     * one consistent stack depth.
     *
     * <p>A bridge is inserted only on the edges that actually carry that guard —
     * the conditional target/fall edges recorded in {@code edgeGuards}. An edge
     * that reaches the join for another reason (an exception handler as the
     * predecessor's second successor, a switch arm, a plain fall-through loop
     * entry) does <em>not</em> establish the guard; asserting it there would cut
     * reachable states and could prove a diverging program terminating. Keying the
     * choice on {@code edgeGuards} rather than "the predecessor has &gt;1
     * successor" is what keeps a do-while whose body sits behind a
     * possibly-throwing statement sound.
     */
    private static void normalizePrefixedJoins(CFG cfg,
            Map<Integer, BasicBlock> idxToBlock,
            Map<Integer, Map<Integer, BytecodeInstruction>> edgeGuards) {
        int nextId = 0;
        for (BasicBlock b : cfg.getBlocks()) nextId = Math.max(nextId, b.getId());
        nextId++;

        // Inverse of idxToBlock (by identity): a translated block -> its raw-block
        // index, so each incoming edge can be looked up in edgeGuards.
        Map<BasicBlock, Integer> blockToIdx = new IdentityHashMap<>();
        for (Map.Entry<Integer, BasicBlock> e : idxToBlock.entrySet()) {
            blockToIdx.put(e.getValue(), e.getKey());
        }

        List<BasicBlock> snapshot = new ArrayList<>(cfg.getBlocks());
        // The method-entry block (index 0) has an implicit incoming path — the call
        // itself — that supplies no operands, so it never carries a guard. It counts
        // as an extra, guard-free predecessor: a do-while whose body IS the entry
        // block (no statement before the loop) reaches itself only on the back edge,
        // so its sole CFG predecessor is that self-edge, yet the entry path still
        // reaches the prefixed body at stack depth 0. Without this its prefix is
        // never split off and pops an empty stack at entry.
        BasicBlock startBlock = snapshot.isEmpty() ? null : snapshot.get(0);
        for (BasicBlock join : snapshot) {
            List<BytecodeInstruction> instrs = join.getInstructions();
            if (instrs.isEmpty()) continue;
            BytecodeInstruction first = instrs.get(0);
            if (!(first instanceof IfEqOfTypeInstruction)
                    && !(first instanceof IfNeOfTypeInstruction)
                    && !(first instanceof IfCmpInstruction)) {
                continue;
            }
            boolean isEntry = (join == startBlock);

            Integer joinIdx = blockToIdx.get(join);
            Map<Integer, BytecodeInstruction> guardsIntoJoin =
                    (joinIdx == null) ? null : edgeGuards.get(joinIdx);

            List<BasicBlock> conditionalPreds = new ArrayList<>();
            List<BasicBlock> allPreds = new ArrayList<>();
            for (Map.Entry<BasicBlock, Set<BasicBlock>> e : cfg.getEdges().entrySet()) {
                if (!e.getValue().contains(join)) continue;
                BasicBlock pred = e.getKey();
                allPreds.add(pred);
                if (guardsIntoJoin == null) continue;
                Integer predIdx = blockToIdx.get(pred);
                BytecodeInstruction edgeGuard =
                        (predIdx == null) ? null : guardsIntoJoin.get(predIdx);
                if (edgeGuard != null && sameGuard(edgeGuard, first)) {
                    conditionalPreds.add(pred);
                }
            }
            if (allPreds.size() + (isEntry ? 1 : 0) <= 1) continue;
            if (conditionalPreds.isEmpty()) continue;

            // BasicBlock.getInstructions() now returns an unmodifiable list — build
            // a fresh block without the prefix and swap it in.
            List<BytecodeInstruction> withoutPrefix = new ArrayList<>(instrs);
            withoutPrefix.remove(0);
            BasicBlock newJoin = new BasicBlock(join.getId(), withoutPrefix);

            cfg.replaceBlock(join, newJoin);
            // Keep both index maps pointing at the replacement: a later join may
            // have this block as its guard-carrying predecessor, and its edge is
            // resolved through blockToIdx -> edgeGuards. Missing the update makes
            // that lookup return null, silently skipping the later join (leaving a
            // prefix that pops an empty stack).
            if (joinIdx != null) {
                idxToBlock.put(joinIdx, newJoin);
                blockToIdx.put(newJoin, joinIdx);
            }

            for (BasicBlock condPred : conditionalPreds) {
                // The join can be its own conditional predecessor: a do-while whose
                // body and bottom test are one block reaches itself on the taken
                // branch (a self-edge). After replaceBlock that predecessor is
                // newJoin.
                BasicBlock actualPred = (condPred == join) ? newJoin : condPred;
                Set<BasicBlock> succs = cfg.getEdges().get(actualPred);
                if (succs == null || !succs.contains(newJoin)) continue;

                List<BytecodeInstruction> bridgeInstrs = new ArrayList<>();
                bridgeInstrs.add(first);
                BasicBlock bridge = new BasicBlock(nextId++, bridgeInstrs);
                cfg.addBlock(bridge);

                succs.remove(newJoin);
                succs.add(bridge);
                cfg.addEdge(bridge, newJoin);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Helpers — CFG wiring
    // -------------------------------------------------------------------------

    private static void connectConditional(
            Map<Integer, List<Integer>> edges,
            BytecodeInstruction[] prefix, boolean[] ambiguous,
            Map<Integer, Map<Integer, BytecodeInstruction>> edgeGuards,
            int from, int targetIdx, int fallIdx,
            BytecodeInstruction condTarget, BytecodeInstruction condFall) {
        if (targetIdx >= 0) {
            assignPrefix(prefix, ambiguous, targetIdx, condTarget);
            recordEdgeGuard(edgeGuards, from, targetIdx, condTarget);
            addEdge(edges, from, targetIdx);
        }
        if (fallIdx >= 0) {
            assignPrefix(prefix, ambiguous, fallIdx, condFall);
            recordEdgeGuard(edgeGuards, from, fallIdx, condFall);
            addEdge(edges, from, fallIdx);
        }
    }

    private static void recordEdgeGuard(Map<Integer, Map<Integer, BytecodeInstruction>> edgeGuards,
                                        int from, int to, BytecodeInstruction guard) {
        edgeGuards.computeIfAbsent(to, k -> new LinkedHashMap<>()).put(from, guard);
    }

    private static void assignPrefix(BytecodeInstruction[] prefix, boolean[] ambiguous,
                                     int idx, BytecodeInstruction cond) {
        if (ambiguous[idx]) return;
        if (prefix[idx] == null) {
            prefix[idx] = cond;
        } else if (!sameGuard(prefix[idx], cond)) {
            // Conflicting guards from different predecessors: drop (sound).
            ambiguous[idx] = true;
            prefix[idx] = null;
        }
        // Same guard from two predecessors (e.g. the body of while (x>0 || y>0),
        // reached from both compare-to-zero edges, each tagged "pushed value > 0"):
        // keep it. Both predecessors establish the same stack-top condition — exactly
        // the disjunctive loop guard — so the prefix stays sound.
    }

    /** Whether two conditional guard instructions assert the same stack-top condition. */
    private static boolean sameGuard(BytecodeInstruction a, BytecodeInstruction b) {
        if (a instanceof IfNeOfTypeInstruction && b instanceof IfNeOfTypeInstruction)
            return ((IfNeOfTypeInstruction) a).getOperand() == ((IfNeOfTypeInstruction) b).getOperand();
        if (a instanceof IfEqOfTypeInstruction && b instanceof IfEqOfTypeInstruction)
            return ((IfEqOfTypeInstruction) a).getOperand() == ((IfEqOfTypeInstruction) b).getOperand();
        if (a instanceof IfCmpInstruction && b instanceof IfCmpInstruction)
            return ((IfCmpInstruction) a).getOp() == ((IfCmpInstruction) b).getOp();
        return false;
    }

    private static void addEdge(Map<Integer, List<Integer>> edges, int from, int to) {
        edges.computeIfAbsent(from, k -> new ArrayList<>()).add(to);
    }

    private static boolean isReturnOrThrow(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        return op == Opcodes.RETURN  || op == Opcodes.ARETURN || op == Opcodes.IRETURN
            || op == Opcodes.LRETURN || op == Opcodes.FRETURN || op == Opcodes.DRETURN
            || op == Opcodes.ATHROW;
    }

    /** A {@code tableswitch}/{@code lookupswitch}: a multi-way branch (not a JumpInsnNode). */
    private static boolean isSwitch(AbstractInsnNode insn) {
        return insn instanceof TableSwitchInsnNode || insn instanceof LookupSwitchInsnNode;
    }

    /** All branch targets of a switch node: every case label plus the default. */
    private static List<LabelNode> switchLabels(AbstractInsnNode insn) {
        List<LabelNode> labels = new ArrayList<>();
        if (insn instanceof TableSwitchInsnNode) {
            TableSwitchInsnNode s = (TableSwitchInsnNode) insn;
            labels.addAll(s.labels);
            labels.add(s.dflt);
        } else if (insn instanceof LookupSwitchInsnNode) {
            LookupSwitchInsnNode s = (LookupSwitchInsnNode) insn;
            labels.addAll(s.labels);
            labels.add(s.dflt);
        }
        return labels;
    }
}
