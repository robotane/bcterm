package fr.univreunion.bcterm.clp;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.BytecodeAliasingAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityEffects;
import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTarget;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTargetResolver;
import fr.univreunion.bcterm.its.ItsVars;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * The CLP clause-emission path of the polyhedral builder: turns one block's
 * relation into Def 53 clauses (5)/(6), with the tight-loop inlining that
 * collapses a guard-led single-predecessor body into its predecessor's edge.
 * Split out of {@link PolyClpRelationBuilder} (pure code motion).
 */
final class PolyClauseEmitter {

    private PolyClauseEmitter() {}

    // =========================================================================
    // Block inlining for tight loops
    // =========================================================================
    //
    // A loop-test block branches to a guard-led loop-body block which loops back.
    // Emitted as separate predicates, the comparison guard (in the body, on its
    // entry-stack operands) and the counter update (also in the body) end up split
    // from the test across a 2-predicate cycle, and a single affine level mapping
    // cannot synthesise a two-variable ranking function (n − i) across that split —
    // only single-variable ones (a down-counter's i). Inlining a guard-led, single-predecessor, call-free
    // successor into its predecessor's edge (compose the whole body relation, the
    // guard included, via seqCompose — which projects the operands onto the locals
    // the loads produced) collapses the loop into ONE self-recursive predicate, the
    // binary-clause shape cTI ranks. So `for (i = 0; i < n; i++)` becomes rankable.

    /** Shared per-method context for edge emission / inlining. */
    static final class EmitCtx {
        final CFG cfg;
        final Map<BasicBlock, Integer> stackAt;
        final Map<BasicBlock, Integer> predCounts;
        final BasicBlock entry;
        final int n;
        final boolean methodNonVoid;
        final String mName;
        final ClpPlContext context;
        final BytecodeCyclicityAnalysis.Result cyclicity;
        final BytecodeSharingAnalysis.Result sharing;
        final BytecodeAliasingAnalysis.Result aliasing;
        final BytecodeTypeAnalysis.Result typing;
        /** Locals holding a method-global integer constant: local index → value.
         *  Used to constant-fold {@code iload <const-local>} (see {@link
         *  PolyDenotations#constantIntLocals} / {@link PolyDenotations#denot}). */
        final Map<Integer, Integer> constLocals;
        /** Heap-mutation effects (per callee) + per-block definite-alias frames,
         *  for the clause-(5) extend^PL call composition (Def 44 MSA/MLA/US/UL). */
        final CyclicityEffects.Summary cycEffects;
        final Map<BasicBlock, ReturnSummaries.Vn> entryVn;
        /** Per-export divergent-clause drop policy (replaces the old mutable statics). */
        final ExportOptions options;

        EmitCtx(CFG cfg, Map<BasicBlock, Integer> stackAt, Map<BasicBlock, Integer> predCounts,
                BasicBlock entry, int n, boolean methodNonVoid, String mName, ClpPlContext context,
                BytecodeCyclicityAnalysis.Result cyclicity, BytecodeSharingAnalysis.Result sharing,
                BytecodeAliasingAnalysis.Result aliasing, BytecodeTypeAnalysis.Result typing,
                Map<Integer, Integer> constLocals,
                CyclicityEffects.Summary cycEffects,
                Map<BasicBlock, ReturnSummaries.Vn> entryVn,
                ExportOptions options) {
            this.cfg = cfg; this.stackAt = stackAt; this.predCounts = predCounts;
            this.entry = entry; this.n = n; this.methodNonVoid = methodNonVoid;
            this.mName = mName; this.context = context; this.cyclicity = cyclicity;
            this.sharing = sharing; this.aliasing = aliasing; this.typing = typing;
            this.constLocals = constLocals; this.cycEffects = cycEffects; this.entryVn = entryVn;
            this.options = options;
        }

        /** A block inlinable into its single predecessor's edge. */
        boolean isInlinable(BasicBlock b) {
            Integer pc = predCounts.get(b);
            Integer sd = stackAt.get(b);
            return b != entry && pc != null && pc.intValue() == 1 && sd != null
                    && PolyClpRelationBuilder.isGuardLed(b) && !hasCall(b);
        }
    }

    private static boolean hasCall(BasicBlock b) {
        for (BytecodeInstruction in : b.getInstructions()) {
            if (in instanceof CallInstruction) return true;
        }
        return false;
    }

    // =========================================================================
    // Per-block clause generation
    // =========================================================================

    static void buildBlock(List<ClpPlClause> result, Program program,
            Method method, String mName, BasicBlock block, CFG cfg,
            int n, int mIn, Map<BasicBlock, Integer> stackAt, boolean blockInLoop,
            boolean methodNonVoid,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            BytecodeTypeAnalysis.Result typing,
            ClpPlContext context, CallTargetResolver callResolver,
            Map<String, PLPolyhedron> returnSummaries, EmitCtx ctx) {

        String functor = ClpPlRelationBuilder.blockFunctor(mName, block, context);
        List<BytecodeInstruction> instrs = block.getInstructions();
        int[] fresh = {0};

        int callIdx = -1;
        for (int i = 0; i < instrs.size(); i++) {
            if (instrs.get(i) instanceof CallInstruction) { callIdx = i; break; }
        }

        if (callIdx < 0) {
            PLPolyhedron c = PolyDenotations.compose(block, n, mIn, 0, instrs.size(),
                    cyclicity, sharing, aliasing, typing, ctx.constLocals);
            List<String> head = PolyClpRelationBuilder.withRet(
                    PolyClpRelationBuilder.headArgs(n, mIn), methodNonVoid);
            // Disequality split (uniform with the ITS path, addMethodToIts): a guard
            // block leading with an integer != emits its two convex halves so the CLP
            // export (cTI/BinTerm) gets the SAME precision context as the ITS export
            // (RaTI). A single-predecessor guard block is inlined instead — split there
            // in emitEdge. Non-guard blocks return [c] (unchanged).
            Set<BasicBlock> succs = cfg.successorsOf(block);
            for (PLPolyhedron rel : PolyClpRelationBuilder.disequalitySplit(c, block, instrs, mIn, typing)) {
                emitRelationClauses(result, functor, head, rel, succs, ctx);
            }
            return;
        }

        // --- call-starting / call-containing block ---
        PLPolyhedron cPre = PolyDenotations.compose(block, n, mIn, 0, callIdx,
                cyclicity, sharing, aliasing, typing, ctx.constLocals);
        int mPre = cPre.getSo();
        CallInstruction call = (CallInstruction) instrs.get(callIdx);
        int p = call.getParameterCount();
        // Slots the call consumes: p params, plus a receiver unless static. Using
        // p+1 for a static call shifts every later slot by one (the LinkedList.size
        // `invokestatic access$000` crash).
        int argc = call.getActualCount();
        int argBase = mPre - argc;

        List<String> head = PolyClpRelationBuilder.withRet(
                PolyClpRelationBuilder.headArgs(n, mIn), methodNonVoid);
        PolyToClp.Emitted emPre = PolyToClp.emit(cPre, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
        boolean calleeNonVoid = !"void".equals(call.getReturnType());

        // Actual-argument variables (top `argc` of the pre-call output stack),
        // compacted to their representatives.
        List<String> calleeArgs = new ArrayList<String>();
        for (int k = 0; k < argc; k++) calleeArgs.add(emPre.repr(ItsVars.OUT_STK + (argBase + k)));
        int calleeN = PolyCallComposition.calleeMaxLocals(program, call);
        // Uninitialised callee locals (beyond the `argc` actuals) are bound to 0,
        // NOT free variables: cTI's specialised CLP(PL) semantics forbids free
        // variables in a predicate call. These slots are overwritten before use
        // in valid bytecode, so binding them to 0 is sound.
        for (int k = argc; k < calleeN; k++) calleeArgs.add("0");

        // Context detection (acyclic + disjointness specialisation) keys off the
        // cyclicity status and pairwise sharing of the actual arguments, named by
        // stack position so the resolver's name mapping ("S<pos>" -> "s<pos>")
        // matches the NC set and the sharing state's canonical block-entry names.
        List<String> resolverArgs = new ArrayList<String>();
        for (int k = 0; k < argc; k++) resolverArgs.add("S" + (argBase + k));
        CallTarget target = callResolver.resolve(method, call, resolverArgs,
                cyclicity.before(block, callIdx), sharing.before(block, callIdx));

        Set<BasicBlock> succs = cfg.successorsOf(block);

        // Clause (5) of TOPLAS 2010 Def 53 — COMPLETE call: bake the call into the
        // block relation via extend^PL (Def 44) and continue to the followers in a
        // SINGLE clause (no m_callee atom). The actual composition — with the call's
        // heap-mutation set, the definite caller↔param value-numbering aliases
        // (US/UL/MSA/MLA/MSA-out) and the precise US/UL share sets — is performed in
        // composedCallContinuation below, the SAME computation the ITS continuation
        // edge reuses, so the CLP clause and the ITS guard stay identical.
        boolean composedCall = PolyCallComposition.isOnlyCall(instrs, callIdx);

        // Clause (6) of Def 53 — DIVERGENT call, emitted PER dispatch target. A call
        // enters the callee's first block directly, so a non-terminating callee makes
        // the caller non-terminating. The paper keeps this clause always and proves the
        // callee's SCC separately with BinTerm; we use cTI, which conflates SCCs and
        // cannot rank a loop whose body holds this (free-variable) callee atom. So — as
        // the sound cTI analogue of BinTerm's per-SCC ranking — we DROP clause (6) for a
        // callee certified universally terminating ({@link PolyClpRelationBuilder#divergentDrop}):
        // it can never be a source of divergence, so the obligation is vacuous and removing it
        // lets cTI rank a loop-with-call (e.g. FactSumList.factSum, LinkedList.size).
        // Only on acyclic actuals, the validated drop condition.
        //
        // A VIRTUAL call may dispatch at runtime to ANY concrete override of its static
        // method: resolveAll enumerates them (Class Hierarchy Analysis) and EACH gets its
        // own clause (6), so a single diverging implementation is not silently dropped by
        // resolving to a (often abstract, body-less) declared method. A monomorphic /
        // non-virtual call yields exactly one target; an unresolved external one carries
        // no drop key (functorBase == null) and is never dropped.
        boolean acyclicActuals = composedCall
                && PolyCallComposition.actualsAcyclic(cyclicity, block, callIdx, argc);
        for (CallTarget t : callResolver.resolveAll(method, call, resolverArgs,
                cyclicity.before(block, callIdx), sharing.before(block, callIdx))) {
            boolean eligible = acyclicActuals && t.functorBase != null;
            if (eligible && ctx.options.dropCandidates != null) ctx.options.dropCandidates.add(t.functorBase);
            boolean drop = eligible && ctx.options.droppableCallees.contains(t.functorBase);
            if (!drop) {
                emitDivergentClause(result, functor, head, emPre, t, calleeArgs,
                        calleeNonVoid, fresh);
            }
        }

        if (composedCall) {
            // Def 53 clause (5) composed call: bake the call into the block relation
            // via extend^PL then compose the post-call tail (composeTail, NOT
            // compose: inside a loop it suppresses the putfield growth bound over a
            // free post-call value — re-introducing it was unsound, a copy loop over
            // a cyclic source became spuriously rankable). The same computation feeds
            // the ITS continuation edge (see addMethodToIts / composedCallContinuation),
            // so the CLP clause and the ITS guard stay identical.
            PLPolyhedron whole = PolyCallComposition.composedCallContinuation(program, method,
                    block, callIdx, n, mIn, blockInLoop, cyclicity, sharing, aliasing, typing,
                    ctx.constLocals, ctx.cycEffects, ctx.entryVn, returnSummaries,
                    callResolver, context);
            emitRelationClauses(result, functor, head, whole, succs, ctx);
            return;
        }

        // Every call block contains exactly one call: the CFG splits a basic block
        // at each invoke (commit 6202c6a "Split CFG blocks at method calls"), so the
        // isOnlyCall() gate above is always true and the Def 53 composition is the
        // SOLE call encoding. The former clause-(5) m_callee delegation + `_ft`
        // fallthrough predicate (a non-paper artifact) has been
        // removed. Reaching here means a multi-call block slipped through — a
        // CFG-construction invariant violation. Fail loudly: the exporters' fail-safe
        // turns this into a sound UNKNOWN for the method, rather than emitting a block
        // with no relation (which would silently corrupt the method's CLP).
        throw new IllegalStateException("multi-call block in " + functor
                + ": the CFG must split at each call (the _ft delegation encoding was "
                + "removed; Def 53 composition handles single-call blocks only)");
    }

    /** Returns a copy of {@code args} with {@code extra} appended. */
    private static List<String> appended(List<String> args, String extra) {
        List<String> a = new ArrayList<String>(args);
        a.add(extra);
        return a;
    }

    /** Successor-atom arguments built from compacted output representatives. */
    private static List<String> succArgs(PolyToClp.Emitted em, int n, int m) {
        List<String> a = new ArrayList<String>();
        for (int j = 0; j < n; j++) a.add(em.repr(ItsVars.OUT_LOC + j));
        for (int k = 0; k < m; k++) a.add(em.repr(ItsVars.OUT_STK + k));
        return a;
    }

    /**
     * Emits the clauses for a block whose input→output relation is the one
     * polyhedron {@code c} (the no-call and opt-in extend^PL cases): a fact binding
     * {@code RET} at an exit block, or one {@code b(v̌) :- c, succ(v̂)} clause per
     * successor, inlining inlinable successors (see above).
     */
    static void emitRelationClauses(List<ClpPlClause> result, String functor,
            List<String> head, PLPolyhedron c, Set<BasicBlock> succs, EmitCtx ctx) {
        if (succs.isEmpty()) {
            int mOut = c.getSo();
            PolyToClp.Emitted em = PolyToClp.emit(c, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
            List<String> cons = new ArrayList<String>(em.constraints);
            if (ctx.methodNonVoid && mOut >= 1) cons.add(PolyClpRelationBuilder.RET
                    + " = " + em.repr(ItsVars.OUT_STK + (mOut - 1)));
            result.add(new ClpPlClause(functor, head, cons, new ArrayList<String>()));
        } else {
            for (BasicBlock s : succs) {
                emitEdge(result, functor, head, c, s, ctx, new HashSet<BasicBlock>());
            }
        }
    }

    /**
     * Emits the edge {@code functor → target} carrying relation {@code c}. When
     * {@code target} is inlinable (and not already on the inline chain), composes
     * target's whole relation into {@code c} and recurses to target's successors
     * (or emits a fact if target is an exit); otherwise emits one clause to
     * {@code target}'s predicate.
     */
    private static void emitEdge(List<ClpPlClause> result, String functor,
            List<String> head, PLPolyhedron c, BasicBlock target, EmitCtx ctx,
            Set<BasicBlock> chain) {
        if (ctx.isInlinable(target) && chain.add(target)) {
            int tMIn = ctx.stackAt.get(target).intValue();
            PLPolyhedron full = PolyDenotations.compose(target, ctx.n, tMIn,
                    0, target.getInstructions().size(),
                    ctx.cyclicity, ctx.sharing, ctx.aliasing, ctx.typing, ctx.constLocals);
            Set<BasicBlock> tsuccs = ctx.cfg.successorsOf(target);
            // Disequality split of the inlined guard block (single-predecessor int !=):
            // split target's relation on its compared operand BEFORE composing it into
            // this edge, so each convex sign-region propagates independently — uniform
            // with the ITS path. Each half is an alternative inline continuation, so it
            // gets its own copy of the inline chain. Non-guard targets yield [full].
            for (PLPolyhedron fh : PolyClpRelationBuilder.disequalitySplit(
                    full, target, target.getInstructions(), tMIn, ctx.typing)) {
                PLPolyhedron merged = c.seqCompose(fh);
                if (tsuccs.isEmpty()) {
                    int mOut = merged.getSo();
                    PolyToClp.Emitted em = PolyToClp.emit(merged, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
                    List<String> cons = new ArrayList<String>(em.constraints);
                    if (ctx.methodNonVoid && mOut >= 1) cons.add(PolyClpRelationBuilder.RET
                            + " = " + em.repr(ItsVars.OUT_STK + (mOut - 1)));
                    result.add(new ClpPlClause(functor, head, cons, new ArrayList<String>()));
                } else {
                    for (BasicBlock ts : tsuccs) {
                        emitEdge(result, functor, head, merged, ts, ctx, new HashSet<BasicBlock>(chain));
                    }
                }
            }
        } else {
            int mOut = c.getSo();
            PolyToClp.Emitted em = PolyToClp.emit(c, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
            String body = ClpPlRelationBuilder.blockFunctor(ctx.mName, target, ctx.context)
                    + "(" + PolyClpRelationBuilder.join(PolyClpRelationBuilder.withRet(
                            succArgs(em, ctx.n, mOut), ctx.methodNonVoid)) + ")";
            result.add(new ClpPlClause(functor, head,
                    new ArrayList<String>(em.constraints), PolyClpRelationBuilder.one(body)));
        }
    }

    /** Emits clause 6 (divergent call): {@code b(v̌) :- c_pre, b_callee_entry(args)}. */
    private static void emitDivergentClause(List<ClpPlClause> result, String functor,
            List<String> head, PolyToClp.Emitted emPre, CallTarget target,
            List<String> calleeArgs, boolean calleeNonVoid, int[] fresh) {
        // Unanalysable in-program callee (audit S1 / A1): route to the shared
        // non-terminating sink as a NULLARY atom — arity-independent of the callee, so
        // one clause `b_unanalysable_diverge :- b_unanalysable_diverge.` (emitted by
        // ClpPlExporter) covers every such call. The actuals are irrelevant: the sink
        // diverges regardless, which is exactly the "cannot prove it terminates" fact.
        if (PolyClpRelationBuilder.DIVERGE_FUNCTOR.equals(target.firstBlockFunctor)) {
            result.add(new ClpPlClause(functor, head, new ArrayList<String>(emPre.constraints),
                    PolyClpRelationBuilder.one(PolyClpRelationBuilder.DIVERGE_FUNCTOR)));
            return;
        }
        List<String> divArgs = calleeNonVoid
                ? appended(calleeArgs, "T" + (fresh[0]++)) : calleeArgs;
        result.add(new ClpPlClause(functor, head, new ArrayList<String>(emPre.constraints),
                PolyClpRelationBuilder.one(target.firstBlockFunctor != null
                        ? target.firstBlockFunctor + "(" + PolyClpRelationBuilder.join(divArgs) + ")"
                        : "true")));
    }
}
