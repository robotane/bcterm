package fr.univreunion.bcterm.clp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.BytecodeAliasingAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityEffects;
import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis.Ty;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis.TypeFrame;
import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.ItsVars;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.ConditionalOperand;
import fr.univreunion.bcterm.bytecode.DivInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTargetResolver;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Builds the CLP(PL) relations of one method from the <em>polyhedral</em>,
 * paper-faithful path-length denotations (Spoto-Mesnard-Payet TOPLAS 2010).
 *
 * <p>Def 53: for each block {@code b}, the constraint
 * {@code c = [[ins1]] ;^PL … ;^PL [[insw]]} is one {@link PLPolyhedron} relating
 * the block's input variables to its outputs; the block clauses are
 * {@code b(v̌) :- c, b_succ(v̂)} (clause 5), plus, for a call-starting block, a
 * divergent-call clause {@code b(v̌) :- c_pre, b_callee(args)} (clause 6).
 *
 * <p>Variable convention (Fig 15): distinct input/output names
 * {@code LI/SI} (the {@code ľ/š} of the head) and {@code LO/SO}
 * (the {@code l̂/ŝ} flowing to a successor), related by {@code c}.
 *
 * <p>Local count is fixed to the method's max-locals across all blocks, so
 * every block predicate (and {@code m_method}) has the same locals arity; this
 * keeps caller→callee predicate arities consistent.  Calls are handled by the
 * faithful Def 53 composition: the call is baked into the block relation via
 * {@code extend^PL} (Def 44) with the Def 51 callee return summary, and the
 * divergent clause 6 covers a non-terminating callee — NOT by delegating to a
 * separate {@code m_callee} predicate (the old {@code _ft} encoding, removed).
 *
 * <p>This is the <b>live</b> builder wired into {@link ClpPlExporter}. The earlier
 * symbolic (non-polyhedral) {@link ClpPlRelationBuilder} is retained only as a
 * comparison/regression baseline; both share its {@link
 * ClpPlRelationBuilder.CallTarget} / {@link ClpPlRelationBuilder.CallTargetResolver}
 * call-resolution types.
 *
 * <p>The builder is split by concern (pure code motion): the Def 37 denotations
 * and their sequential composition live in {@link PolyDenotations}, the Def
 * 44/50/51 call composition in {@link PolyCallComposition}, the CLP clause
 * emission (with tight-loop inlining) in {@link PolyClauseEmitter}, and the ITS
 * export path in {@link PolyItsEmitter}. This class keeps the two entry points
 * ({@link #build}, {@link #addMethodToIts}), the shared block-level splits and
 * CFG/frame/naming helpers, and the externally-used delegates.
 */
public final class PolyClpRelationBuilder {

    private PolyClpRelationBuilder() {}

    // =========================================================================
    // Entry point
    // =========================================================================

    public static List<ClpPlClause> build(Method method, int initLocals,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            BytecodeTypeAnalysis.Result typing,
            ClpPlContext context,
            CallTargetResolver callResolver,
            Program program,
            Map<String, PLPolyhedron> returnSummaries,
            CyclicityEffects.Summary cycEffects,
            ExportOptions options) {

        List<ClpPlClause> result = new ArrayList<ClpPlClause>();
        String mName = method.functorBase();
        CFG cfg = method.getCfg();
        List<BasicBlock> blocks = cfg.getBlocks();
        if (blocks.isEmpty()) return result;

        int n = maxLocals(method, initLocals);
        BasicBlock entry = method.getStartBlock() != null ? method.getStartBlock() : blocks.get(0);

        // Entry-stack depth per block (locals fixed at n).
        Map<BasicBlock, Integer> stackAt = stackDepths(cfg, entry, typing);

        // A value-returning method threads its return value's path length as a
        // trailing output argument RET of every block predicate, bound at the
        // exit blocks to the returned value's path length. This lets cTI relate
        // a call's result to the callee's inputs, so a caller that traverses the
        // result (e.g. tail.reverse().append(…)) can be ranked. Void methods are
        // unaffected. (See the Def 51 callee-summary discussion in the docs.)
        boolean methodNonVoid = !"void".equals(method.getOutputType());

        // Method-entry clause: m_<name>(L..., [RET]) :- b_<name>_entry(L..., [RET]).
        List<String> mArgs = names(ItsVars.IN_LOC, n);
        List<String> mHead = withRet(mArgs, methodNonVoid);
        String entryAtom = ClpPlRelationBuilder.blockFunctor(mName, entry, context)
                + "(" + join(mHead) + ")";
        result.add(new ClpPlClause(methodFunctor(mName, context), mHead,
                new ArrayList<String>(), one(entryAtom)));

        Set<BasicBlock> looping = blocksOnCycle(cfg);
        // Per-block definite-alias frame (value numbering) for the clause-(5)
        // extend^PL: the same machinery the summary fixpoint uses, so the builder's
        // call composition carries MSA/MLA/MSA-out aliases (Def 44) instead of an
        // unsound empty-alias shortcut.
        Map<BasicBlock, ReturnSummaries.Vn> entryVn =
                ReturnSummaries.valueNumbering(cfg, entry, n, stackAt);
        PolyClauseEmitter.EmitCtx ctx = new PolyClauseEmitter.EmitCtx(
                cfg, stackAt, predecessorCounts(cfg), entry, n,
                methodNonVoid, mName, context, cyclicity, sharing, aliasing, typing,
                PolyDenotations.constantIntLocals(cfg, entry), cycEffects, entryVn, options);
        for (BasicBlock block : blocks) {
            Integer mIn = stackAt.get(block);
            if (mIn == null) continue;
            if (ctx.isInlinable(block)) continue;   // inlined into its predecessor's edge
            PolyClauseEmitter.buildBlock(result, program, method, mName, block, cfg,
                    n, mIn.intValue(), stackAt, looping.contains(block), methodNonVoid,
                    cyclicity, sharing, aliasing, typing, context, callResolver,
                    returnSummaries, ctx);
        }
        return result;
    }

    /** The state-frame size {@code [locals, maxStack]} of {@code method}. */
    public static int[] frameSize(Program program, Method method, int initLocals) {
        CFG cfg = method.getCfg();
        List<BasicBlock> blocks = cfg.getBlocks();
        int n = maxLocals(method, initLocals);
        // Reserve room for the field-counter ghost locals (same count addMethodToIts
        // appends) so the uniform global frame has a column for each — both the direct
        // this.f promotion and the through-accessor-call promotion.
        n += FieldGhostPromotion.analyze(method, n).ghostCount;
        n += AccessorFieldGhostPromotion.analyze(method, program, n).ghostCount;
        if (blocks.isEmpty()) return new int[]{n, 0};
        BasicBlock entry = method.getStartBlock() != null ? method.getStartBlock() : blocks.get(0);
        BytecodeTypeAnalysis.Result typing = BytecodeTypeAnalysis.analyze(method, n);
        Map<BasicBlock, Integer> stackAt = stackDepths(cfg, entry, typing);
        int ms = 0;
        for (Integer s : stackAt.values()) if (s != null) ms = Math.max(ms, s.intValue());
        return new int[]{n, ms};
    }

    /** ITS export of one method — see {@link PolyItsEmitter#addMethodToIts}. */
    public static void addMethodToIts(IntegerTransitionSystem its, Method method, int initLocals,
            int frameLocals, int frameStack,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            BytecodeTypeAnalysis.Result typing,
            ClpPlContext context,
            CallTargetResolver callResolver,
            Program program,
            CyclicityEffects.Summary cycEffects,
            Map<String, PLPolyhedron> returnSummaries,
            java.util.Set<String> droppableCallees,
            java.util.Set<String> candidateSink) {
        addMethodToIts(its, method, initLocals, frameLocals, frameStack,
                cyclicity, sharing, aliasing, typing, context, callResolver, program,
                cycEffects, returnSummaries, droppableCallees, candidateSink, false);
    }

    /** As {@link #addMethodToIts}, with {@code skeleton = true} emitting the method's
     *  structure (same locations, same edges, same call-target resolution — hence the
     *  same context-specialised callee-entry names) with trivial guards/updates and no
     *  Apron compose. See {@link PolyItsEmitter#addMethodToIts} for the observability
     *  argument that makes this byte-identical for every consulted proof. */
    public static void addMethodToIts(IntegerTransitionSystem its, Method method, int initLocals,
            int frameLocals, int frameStack,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            BytecodeTypeAnalysis.Result typing,
            ClpPlContext context,
            CallTargetResolver callResolver,
            Program program,
            CyclicityEffects.Summary cycEffects,
            Map<String, PLPolyhedron> returnSummaries,
            java.util.Set<String> droppableCallees,
            java.util.Set<String> candidateSink,
            boolean skeleton) {
        PolyItsEmitter.addMethodToIts(its, method, initLocals, frameLocals, frameStack,
                cyclicity, sharing, aliasing, typing, context, callResolver, program,
                cycEffects, returnSummaries, droppableCallees, candidateSink, skeleton);
    }

    // =========================================================================
    // Shared block-relation splits (both export paths)
    // =========================================================================

    /**
     * If block {@code b}'s leading guard pseudo-instruction (prepended by the
     * importer at index 0) is a non-convex <em>integer</em> disequality — the
     * {@code != 0} edge of {@code ifne}/{@code ifeq} ({@link ConditionalOperand#INT_ZERO})
     * or the {@code !=} edge of {@code if_icmpne} ({@link IfCmpInstruction.Op#NE}) —
     * returns the two convex halves of {@code c} ({@code x ≥ 1 ∪ x ≤ −1}, resp.
     * {@code x ≥ y+1 ∪ x ≤ y−1}); otherwise the singleton {@code [c]}.
     *
     * <p>Restricted to {@code int} operands via the type frame: a non-null reference
     * compare ({@code if_acmpne}) is excluded because distinct objects say nothing
     * about their path-lengths, so splitting it would be unsound. An empty split
     * (guard unsatisfiable here) falls back to {@code [c]} (sound over-approximation).
     */
    static List<PLPolyhedron> disequalitySplit(PLPolyhedron c, BasicBlock b,
            List<BytecodeInstruction> instrs, int mIn, BytecodeTypeAnalysis.Result typing) {
        if (instrs.isEmpty()) return Collections.singletonList(c);
        BytecodeInstruction g = instrs.get(0);
        TypeFrame tf = typing != null ? typing.before(b, 0) : null;
        List<PLPolyhedron> halves = null;
        if (g instanceof IfNeOfTypeInstruction
                && ((IfNeOfTypeInstruction) g).getOperand() == ConditionalOperand.INT_ZERO
                && mIn >= 1 && tf != null && tf.stack(mIn - 1) == Ty.INT) {
            halves = c.splitInputNonZero(mIn - 1);
        } else if (g instanceof IfCmpInstruction
                && ((IfCmpInstruction) g).getOp() == IfCmpInstruction.Op.NE
                && mIn >= 2 && tf != null
                && tf.stack(mIn - 1) == Ty.INT && tf.stack(mIn - 2) == Ty.INT) {
            halves = c.splitInputCmpNe(mIn - 2, mIn - 1);
        }
        return halves == null || halves.isEmpty() ? Collections.singletonList(c) : halves;
    }

    /**
     * If block {@code b} has exactly one constant-divisor integer division whose
     * dividend is an unmodified input local, returns that local's slot; else {@code -1}.
     * Recognises the canonical {@code x = x / c} shape: {@code iload d; <push c>; idiv}
     * with the divisor a constant {@code c ≥ 2} (possibly via a block-local {@code y = c}
     * store, see {@link PolyDenotations#topConstOperand}) and slot {@code d} never written
     * ({@code store} / {@code iinc}) before the division, so the input local {@code li_d}
     * equals the dividend value at the {@code idiv}. The caller then guards the floor
     * region by {@code li_d ≥ 0} — sound precisely because that is when {@code idiv} is floor.
     */
    static int divSignSplitLocal(BasicBlock b, List<BytecodeInstruction> instrs,
            Map<Integer, Integer> constLocals) {
        int di = -1;
        for (int i = 0; i < instrs.size(); i++) {
            if (instrs.get(i) instanceof DivInstruction) {
                if (di >= 0) return -1;                 // more than one division — bail
                di = i;
            }
        }
        if (di < 2) return -1;
        Integer c = PolyDenotations.topConstOperand(b, di, constLocals);
        if (c == null || c.intValue() < 2) return -1;   // non-constant / unit divisor
        BytecodeInstruction dividend = instrs.get(di - 2);
        if (!(dividend instanceof LoadInstruction)) return -1;
        int d = ((LoadInstruction) dividend).getIndex();
        for (int i = 0; i < di; i++) {                  // slot d unmodified ⇒ li_d = dividend
            BytecodeInstruction in = instrs.get(i);
            if (in instanceof StoreInstruction && ((StoreInstruction) in).getIndex() == d) return -1;
            if (in instanceof IncInstruction && ((IncInstruction) in).getIndex() == d) return -1;
        }
        return d;
    }

    /** {@code RET} is the path length of a non-void method's return value. */
    static final String RET = "RET";

    /**
     * Opt-in (Def 50/51): encode a call by baking the callee's body summary into
     * the divergent clause (6) when the callee is certified universally terminating
     * (see {@code droppableCallees}). This is the sound cTI analogue of BinTerm's
     * per-SCC ranking — NOT a change of encoding (clauses (5) and (6) are always the
     * faithful Def 53 ones), only the omission of a logically-redundant clause (6)
     * for a callee that can never diverge. It recovers the paper's reported RESULTS
     * (e.g. FactSumList.factSum terminates): the free-variable callee atom that
     * clause (6) puts on a caller's loop otherwise blocks the affine level mapping.
     *
     * <p>On by default. Disable with {@code -Dbcterm.divergentDrop=false} for the
     * strict, drop-free Def 53 encoding — then a loop-with-call traversal stays
     * UNKNOWN under a single affine level mapping. Driving the drop is
     * {@link fr.univreunion.bcterm.Main}'s two-pass (a first cTI pass over the full
     * sound CLP certifies the universal callees), which it now passes per-export via
     * {@link ExportOptions} — the {@code droppableCallees} input and the
     * {@code dropCandidates} collector — rather than through global mutable state.
     */
    public static final boolean divergentDrop =
            Boolean.parseBoolean(System.getProperty("bcterm.divergentDrop", "true"));

    /** Appends the method's return-output variable to an argument list when non-void. */
    static List<String> withRet(List<String> args, boolean nonVoid) {
        if (!nonVoid) return args;
        List<String> a = new ArrayList<String>(args);
        a.add(RET);
        return a;
    }

    // =========================================================================
    // CFG structure
    // =========================================================================

    /**
     * Blocks that lie on a CFG cycle (a block that can reach itself through
     * successor edges). Used to decide whether a call block's post-call tail
     * belongs to a loop: only then is a putfield growth bound over an
     * unknown-length value suppressed (see {@link PolyCallComposition#composeTail}).
     */
    static Set<BasicBlock> blocksOnCycle(CFG cfg) {
        Set<BasicBlock> onCycle = new LinkedHashSet<BasicBlock>();
        for (BasicBlock b : cfg.getBlocks()) {
            if (reaches(cfg, b, b)) onCycle.add(b);
        }
        return onCycle;
    }

    /** True iff {@code target} is reachable from a successor of {@code start}. */
    private static boolean reaches(CFG cfg, BasicBlock start, BasicBlock target) {
        Deque<BasicBlock> q = new ArrayDeque<BasicBlock>(cfg.successorsOf(start));
        Set<BasicBlock> seen = new HashSet<BasicBlock>();
        while (!q.isEmpty()) {
            BasicBlock b = q.poll();
            if (b == target) return true;
            if (seen.add(b)) q.addAll(cfg.successorsOf(b));
        }
        return false;
    }

    /** True iff the block's first instruction is a comparison guard. */
    static boolean isGuardLed(BasicBlock b) {
        List<BytecodeInstruction> in = b.getInstructions();
        if (in.isEmpty()) return false;
        BytecodeInstruction g = in.get(0);
        return g instanceof IfCmpInstruction
                || g instanceof IfEqOfTypeInstruction
                || g instanceof IfNeOfTypeInstruction;
    }

    /** Predecessor count of every block (number of incoming CFG edges). */
    private static Map<BasicBlock, Integer> predecessorCounts(CFG cfg) {
        Map<BasicBlock, Integer> pc = new LinkedHashMap<BasicBlock, Integer>();
        for (BasicBlock b : cfg.getBlocks()) {
            for (BasicBlock s : cfg.successorsOf(b)) {
                Integer cur = pc.get(s);
                pc.put(s, Integer.valueOf(cur == null ? 1 : cur.intValue() + 1));
            }
        }
        return pc;
    }

    // =========================================================================
    // Frames and locals
    // =========================================================================

    static int maxLocals(Method method, int initLocals) {
        int max = initLocals;
        for (BasicBlock b : method.getCfg().getBlocks()) {
            for (BytecodeInstruction in : b.getInstructions()) {
                if (in instanceof LoadInstruction) max = Math.max(max, ((LoadInstruction) in).getIndex() + 1);
                else if (in instanceof StoreInstruction) max = Math.max(max, ((StoreInstruction) in).getIndex() + 1);
                else if (in instanceof IncInstruction) max = Math.max(max, ((IncInstruction) in).getIndex() + 1);
            }
        }
        return max;
    }

    /**
     * Entry-stack depth per reachable block, read from the single Kildall
     * fixpoint ({@link BytecodeTypeAnalysis}) rather than re-walked here. The
     * former hand-maintained {@code exitStack} simulator duplicated {@code
     * BytecodeTypeAnalysis.step}'s per-opcode stack deltas (one of four such
     * copies the audit flagged); the type analysis already computes the same
     * depth via {@link TypeFrame#stackCount()} (verified 0 mismatch across the
     * corpus, 138 methods / 515 blocks). BFS preserves the prior reachable-set
     * and key ordering; the depth value now comes from {@code typing}.
     */
    static Map<BasicBlock, Integer> stackDepths(CFG cfg, BasicBlock entry,
            BytecodeTypeAnalysis.Result typing) {
        Map<BasicBlock, Integer> depth = new LinkedHashMap<BasicBlock, Integer>();
        if (entry == null) return depth;
        Deque<BasicBlock> q = new ArrayDeque<BasicBlock>();
        Set<BasicBlock> seen = new HashSet<BasicBlock>();
        q.add(entry); seen.add(entry);
        while (!q.isEmpty()) {
            BasicBlock b = q.poll();
            int d = typing.entryStackDepth(b);
            depth.put(b, d < 0 ? 0 : d);   // -1 (typing-unreachable) clamps to 0, as before
            for (BasicBlock s : cfg.successorsOf(b)) {
                if (seen.add(s)) q.add(s);
            }
        }
        return depth;
    }

    static BytecodeInstruction instrAt(BasicBlock block, int i) {
        return block.getInstructions().get(i);
    }

    // =========================================================================
    // Naming
    // =========================================================================

    private static String methodFunctor(String mName, ClpPlContext context) {
        return "m_" + mName + context.suffix();
    }

    /**
     * Functor of the shared non-terminating sink location. A call resolving to an
     * in-program method that BCTerm could not analyse (an unmodelled opcode, or a
     * method whose import failed → {@code unsupported}) routes its divergent edge
     * (Def 53 clause 6) here instead of to a body-less location that would act as a
     * <em>terminating</em> sink: we cannot prove such a callee terminates, so it
     * must be modelled as possibly diverging, otherwise its callers are unsoundly
     * proved terminating (audit S1 / open-world A1). An EXTERNAL callee (absent from
     * the program — a library method) keeps the documented open-world "it returns"
     * assumption and does NOT route here.
     */
    public static final String DIVERGE_FUNCTOR = "b_unanalysable_diverge";

    /** Divergent-sink location — see {@link PolyItsEmitter#addDivergentSink}. */
    public static void addDivergentSink(IntegerTransitionSystem its, int frameLocals, int frameStack) {
        PolyItsEmitter.addDivergentSink(its, frameLocals, frameStack);
    }

    static List<String> headArgs(int n, int m) {
        List<String> a = names(ItsVars.IN_LOC, n);
        a.addAll(names(ItsVars.IN_STK, m));
        return a;
    }

    static List<String> outArgs(int n, int m) {
        List<String> a = names(ItsVars.OUT_LOC, n);
        a.addAll(names(ItsVars.OUT_STK, m));
        return a;
    }

    private static List<String> names(String prefix, int count) {
        List<String> a = new ArrayList<String>();
        for (int i = 0; i < count; i++) a.add(prefix + i);
        return a;
    }

    static List<String> one(String s) {
        List<String> l = new ArrayList<String>();
        l.add(s);
        return l;
    }

    static String join(List<String> args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(args.get(i));
        }
        return sb.toString();
    }

    // =========================================================================
    // Externally-used delegates (pure code motion kept API-stable)
    // =========================================================================

    /** Def 44 call composition — see {@link PolyCallComposition#composeCall}. */
    public static PLPolyhedron composeCall(
            PLPolyhedron state, int n, int p, boolean calleeNonVoid,
            PLPolyhedron calleeSummary,
            Set<Integer> modified,
            Map<Integer, Integer> stackAliases,
            Map<Integer, Integer> localAliases) {
        return PolyCallComposition.composeCall(state, n, p, calleeNonVoid, calleeSummary,
                modified, stackAliases, localAliases);
    }

    /** Def 37 per-instruction denotation — see {@link PolyDenotations#denot}. */
    static PLPolyhedron denot(BasicBlock block, BytecodeInstruction instr,
            int idx, int n, int m, boolean valueKnown,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals) {
        return PolyDenotations.denot(block, instr, idx, n, m, valueKnown,
                cyclicity, sharing, typing, constLocals);
    }
}
