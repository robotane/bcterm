package fr.univreunion.bcterm.clp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.BytecodeAliasingAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityEffects;
import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.sharing.Sh;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTarget;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTargetResolver;
import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.ItsLinearConstraint;
import fr.univreunion.bcterm.its.ItsLinearExpression;
import fr.univreunion.bcterm.its.ItsLocation;
import fr.univreunion.bcterm.its.ItsTransition;
import fr.univreunion.bcterm.its.ItsVars;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * The ITS export path of the polyhedral builder: emits one method's locations
 * and transitions (Def 53 clauses 5/6 as ITS edges) into the shared
 * whole-program {@link IntegerTransitionSystem}, plus the divergent-sink
 * location. Split out of {@link PolyClpRelationBuilder} (pure code motion).
 */
final class PolyItsEmitter {

    private static final java.util.logging.Logger logger =
            java.util.logging.Logger.getLogger(PolyClpRelationBuilder.class.getName());

    private PolyItsEmitter() {}

    /**
     * Adds {@code method}'s locations and transitions, analysed in one
     * {@code context}, to a shared whole-program {@link IntegerTransitionSystem},
     * <em>without inlining</em> (one location per CFG block; iRankFinder/KoAT rank
     * multi-location cycles natively).
     *
     * <p><b>Context-sensitive interprocedural calls (sound for termination).</b> A
     * call transitions to the callee's entry location <em>in the call-site's
     * context</em> — {@code callResolver} computes that context from the actuals'
     * cyclicity/sharing exactly as the cTI export does (clause #5), and the callee
     * is also emitted in that context, so e.g. {@code walk}'s strict path-length
     * decrease (only valid for an acyclic argument) becomes available to the caller
     * that passes a freshly-built list. Because the callee's own transitions are
     * already analysed in the right context, the actuals and the post-call frame
     * can be havoced (a sound over-approximation) — only the control flow into the
     * callee and the continuation is preserved. A divergent or infinitely-recursive
     * callee is then a non-terminating ITS path (cTI's clause #6); a callee not in
     * the program (a library method) is left to the open-world assumption that it
     * returns.
     *
     * <p>Uniform state vector {@code LI0..LI(frameLocals-1), SI0..SI(frameStack-1)}
     * — every location across the whole program shares it (the KoAT parser requires
     * a single arity); a method using fewer slots leaves the surplus unconstrained.
     *
     * <p><b>Skeleton mode</b> ({@code skeleton = true}, the acyclic-fragment pruning of
     * {@code -Dbcterm.skipAcyclicFragments}): emits the method's exact STRUCTURE — the
     * same locations in the same order, the same (source, target) edges including the
     * clause-(5)/(6) descent edges with the same context-specialised callee-entry names
     * (call-target resolution runs in full) — but every guard is empty and every update
     * is havoc: no Apron compose is performed, which is the dominant fragment cost.
     *
     * <p><b>Why this is byte-identical for every consulted proof.</b> A skeleton method
     * is acyclic-trivial AND not forward-reachable from any cycle-reaching location (the
     * safe-skip criterion). Hence (a) no ranked SCC contains or is entered through one of
     * its transitions (anything reachable from its body is itself cycle-free, else its
     * entry would reach a cycle), (b) its body is a dead-end region of any proof subgraph
     * that includes it: flows into it never rejoin a location whose invariant or ranking
     * matters. The only observable facts about the fragment are its location NAMES,
     * ORDER, arities, edge endpoints and supported flags — all preserved exactly; only
     * the guard/update CONTENT differs, which the argument above makes invisible. In
     * particular the acyclic-inputs tier keeps probing the same (possibly dangling)
     * context-specialised entry locations in the same order as the full build.
     */
    static void addMethodToIts(IntegerTransitionSystem its, Method method, int initLocals,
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

        String mName = method.functorBase();
        CFG cfg = method.getCfg();
        List<BasicBlock> blocks = cfg.getBlocks();
        if (blocks.isEmpty()) return;

        int n = PolyClpRelationBuilder.maxLocals(method, initLocals);
        // Integer instance fields used as loop counters, promoted to ghost locals
        // appended above the real locals (field counter, Family B). The ghost slots
        // [maxLocals, maxLocals+ghostCount) are part of this method's frame; the
        // global frameLocals already reserves room (frameSize adds the same count).
        FieldGhostPromotion.Result ghosts = FieldGhostPromotion.analyze(method, n);
        Map<BytecodeInstruction, Integer> fieldGhosts =
                new java.util.IdentityHashMap<BytecodeInstruction, Integer>(ghosts.ghostAccess);
        n += ghosts.ghostCount;
        // Integer field counter accessed through trivial getter/setter CALLS, promoted
        // to a ghost local (costa09-example_4, Family B field-through-summary). The
        // promoted accessor calls join fieldGhosts; their blocks then carry no
        // "effective" call (hasEffectiveCall) and are exported through the call-free
        // composition, where denot turns the getter/setter into the ghost read/write.
        AccessorFieldGhostPromotion.Result accGhosts =
                AccessorFieldGhostPromotion.analyze(method, program, n);
        fieldGhosts.putAll(accGhosts.callGhost);
        n += accGhosts.ghostCount;
        BasicBlock entry = method.getStartBlock() != null ? method.getStartBlock() : blocks.get(0);
        Map<BasicBlock, Integer> stackAt = PolyClpRelationBuilder.stackDepths(cfg, entry, typing);
        Map<Integer, Integer> constLocals = PolyDenotations.constantIntLocals(cfg, entry);
        // Value numbering + loop membership for the composed-call continuation guard
        // (composedCallContinuation), mirroring buildBlock's EmitCtx.
        Map<BasicBlock, ReturnSummaries.Vn> entryVn =
                ReturnSummaries.valueNumbering(cfg, entry, n, stackAt);
        Set<BasicBlock> onCycle = PolyClpRelationBuilder.blocksOnCycle(cfg);
        // Read per method (not per class-load) so an in-process A/B can toggle it.
        boolean recursiveContSummary = Boolean.getBoolean("bcterm.recursiveContSummary");
        // -Dbcterm.callPreCse (default OFF): share the ONE pre-call composition a call
        // instruction needs instead of recomputing it at each of its three consumers.
        boolean callPreCse = Boolean.getBoolean("bcterm.callPreCse");

        List<String> stateVars = PolyClpRelationBuilder.headArgs(frameLocals, frameStack);
        List<ItsLinearExpression> havoc = exprs(PolyClpRelationBuilder.outArgs(frameLocals, frameStack));
        List<ItsLinearConstraint> noGuard = Collections.emptyList();

        Map<BasicBlock, ItsLocation> loc = new LinkedHashMap<BasicBlock, ItsLocation>();
        for (BasicBlock b : blocks) {
            if (stackAt.get(b) == null) continue;                  // unreachable
            ItsLocation l = new ItsLocation(
                    ClpPlRelationBuilder.blockFunctor(mName, b, context), stateVars);
            loc.put(b, l);
            its.addLocation(l);
        }

        for (BasicBlock b : blocks) {
            ItsLocation src = loc.get(b);
            if (src == null) continue;
            int mIn = stackAt.get(b).intValue();
            List<BytecodeInstruction> instrs = b.getInstructions();
            Set<BasicBlock> succs = cfg.successorsOf(b);

            if (PolyCallComposition.hasEffectiveCall(b, fieldGhosts)) {
                int firstCall = -1;
                for (int ci = 0; ci < instrs.size(); ci++) {
                    if (instrs.get(ci) instanceof CallInstruction) { firstCall = ci; break; }
                }
                // The pre-call composition of the FIRST call, kept for continuationUpdates
                // below (single-call blocks: firstCall is that call, so it is the very same
                // fold the divergent-edge guard already paid for). Null when CSE is off.
                PreCall firstCallPre = null;
                // Connect each call to its callee's entry IN THE CALL-SITE CONTEXT.
                for (int ci = 0; ci < instrs.size(); ci++) {
                    if (!(instrs.get(ci) instanceof CallInstruction)) continue;
                    CallInstruction call = (CallInstruction) instrs.get(ci);
                    PreCall pre = (callPreCse && !skeleton)
                            ? new PreCall(b, n, mIn, ci, cyclicity, sharing, aliasing, typing,
                                    constLocals)
                            : null;
                    if (ci == firstCall) firstCallPre = pre;
                    // Divergent call (Def 53 clause 6), one transition PER dispatch
                    // target: a virtual call reaches any concrete override (CHA,
                    // resolveCalleeEntries), so each implementation's (possibly
                    // diverging) subsystem is entered — a single edge to the abstract
                    // declared method would model the call as a terminating sink.
                    List<String> calleeEntries = resolveCalleeEntries(method, b, ci, call, n, mIn,
                            cyclicity, sharing, aliasing, typing, constLocals, callResolver,
                            droppableCallees, candidateSink, skeleton, pre);
                    if (!calleeEntries.isEmpty()) {
                        // Bind the callee's entry arguments to the actual call arguments
                        // — exactly the CLP's b_callee(SO_argBase…). Without this the
                        // recursive descent (e.g. reverse on the tail) loses its
                        // decreasing argument and no ranking can prove it. The pre-call
                        // composition is the guard so the actuals (SO slots) are tied to
                        // the caller state. Same guard/binding for every target.
                        // Skeleton: same edges, empty guard, havoc binds (unobservable —
                        // see the class-level skeleton contract).
                        List<ItsLinearConstraint> argGuard;
                        List<ItsLinearExpression> argBind;
                        if (skeleton) {
                            argGuard = noGuard;
                            argBind = havoc;
                        } else {
                            PLPolyhedron cPre = preCall(pre, b, n, mIn, ci,
                                    cyclicity, sharing, aliasing, typing, constLocals);
                            argGuard = ItsConstraints.extract(cPre, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
                            argBind = divergentCallUpdates(
                                    cPre, call, frameLocals, frameStack, havoc);
                        }
                        for (String calleeEntry : calleeEntries) {
                            its.addTransition(new ItsTransition(src,
                                    new ItsLocation(calleeEntry, stateVars), argGuard, argBind));
                        }
                    }
                }
                // Continuation: control returns to b's successors. Preserve the
                // caller locals/stack the call cannot change (Def 44 US/UL) via the
                // per-slot survivor threading (continuationUpdates) — the explicit-
                // update shape that keeps a loop counter alive across a PRE-LOOP
                // prelude call (e.g. `e = new Exc()` before the up-counter loop in
                // Exc.main_exc) and that iRankFinder's invariant propagation relies
                // on (replacing it with a guarded-havoc edge there makes iRankFinder
                // lose the loop's `19 - i` ranking — measured regression).
                //
                // BUT when the call block itself lies ON the loop cycle, the post-call
                // tail can carry the loop's strict decrease: `cursor = cursor.next` in
                // Sharing.expand sits in the tail after the `new Sharing(...)` <init>,
                // on the loop back-edge. continuationUpdates encodes each local only as
                // "kept (LI=LO)" or "free", never "LI2 - 1", so that decrease was lost
                // as an empty guard. For a cyclic call block we instead reuse
                // buildBlock's Def 53 clause-(5) relation (composedCallContinuation)
                // verbatim and carry the WHOLE input→output relation as the edge guard
                // with havoc updates — the same faithful shape the call-free loop edges
                // use — surfacing the decrease the ranker needs. Multi-call blocks fall
                // back to survivor threading (sound).
                //
                // A whole-program ITS cycle is either an intraprocedural CFG cycle
                // (onCycle) or runs through a CALL-GRAPH cycle. -Dbcterm.
                // recursiveContSummary (default OFF) extends the same faithful
                // composition to the single-call blocks of a method on a CHA
                // call-graph cycle (CallGraphRecursion): there the survivor-threaded
                // continuation havocs the result slot, so the return of a bottom-up-
                // cut callee re-enters the recursion with an unconstrained value and
                // the caller's cycle carries no input/output relation at all — the
                // dominant precision loss behind the Kitten TERMINATES exposed by
                // descentCtxFallback (recover111 ventilation). Same
                // summary table, same extend^PL, same fallbacks (a ⊤/⊥/unusable
                // summary composes conservatively; null falls back to survivor
                // threading), so soundness is unchanged.
                List<ItsLinearExpression> contUpd = havoc;
                List<ItsLinearConstraint> contGuard = noGuard;
                int otherCalls = 0;
                for (BytecodeInstruction in : instrs) if (in instanceof CallInstruction) otherCalls++;
                if (!skeleton && firstCall >= 0 && otherCalls == 1) {
                    boolean onItsCycle = onCycle.contains(b)
                            || (recursiveContSummary
                                    && CallGraphRecursion.onCallCycle(program, method));
                    PLPolyhedron whole = onItsCycle
                            ? PolyCallComposition.composedCallContinuation(program, method, b,
                                    firstCall, n, mIn,
                                    true, cyclicity, sharing, aliasing, typing, constLocals,
                                    cycEffects, entryVn, returnSummaries, callResolver, context)
                            : null;
                    if (whole != null) {
                        contGuard = ItsConstraints.extract(whole, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
                        contUpd = havoc;
                    } else {
                        contUpd = continuationUpdates(b, firstCall, n, mIn, frameLocals, frameStack,
                                cyclicity, sharing, aliasing, typing, constLocals, program,
                                cycEffects, firstCallPre);
                    }
                }
                for (BasicBlock s : succs) {
                    ItsLocation tgt = loc.get(s);
                    if (tgt != null) its.addTransition(new ItsTransition(src, tgt, contGuard, contUpd));
                }
                continue;
            }

            if (succs.isEmpty()) continue;                          // terminal: trivially terminating
            if (skeleton) {
                // Structure only: one edge per successor, empty guard, havoc updates,
                // LOSSY. Same (source, target) pairs as the full build's split loop —
                // multiplicity differs but endpoints/registration order do not, and a
                // skeleton body's transitions are never inside a ranked SCC.
                for (BasicBlock s : succs) {
                    ItsLocation tgt = loc.get(s);
                    if (tgt != null) its.addTransition(new ItsTransition(src, tgt, noGuard, havoc, false));
                }
                continue;
            }
            PLPolyhedron c = PolyDenotations.compose(b, n, mIn, 0, instrs.size(),
                    cyclicity, sharing, aliasing, typing, constLocals, false, fieldGhosts);
            // Constant-divisor integer division (x = x / c, c ≥ 2): the truncation
            // envelope is loose by (c-1) at the boundary, so it admits x' = x at x = 1
            // and cannot rank a halving loop. The FLOOR envelope ranks it but is sound
            // only for a non-negative dividend. Split the block on the dividend's sign:
            // region A (dividend ≥ 0) carries the tight floor relation, region B
            // (dividend ≤ -1) the sound truncation relation. The union is exactly idiv
            // (sound + complete); a `while (x>0) x/=c` loop has only region A feasible
            // and ranks by x. dDiv = the input-local slot the dividend reads, or -1.
            int dDiv = PolyClpRelationBuilder.divSignSplitLocal(b, instrs, constLocals);
            List<PLPolyhedron> rels;
            if (dDiv >= 0) {
                PLPolyhedron floorRel = PolyDenotations.compose(b, n, mIn, 0, instrs.size(),
                        cyclicity, sharing, aliasing, typing, constLocals, true, fieldGhosts);
                rels = new ArrayList<PLPolyhedron>(2);
                PLPolyhedron a = floorRel.meetInputLocalNonNeg(dDiv);   // dividend ≥ 0: floor
                PLPolyhedron bNeg = c.meetInputLocalNeg(dDiv);          // dividend ≤ -1: truncation
                if (!a.isBottom()) rels.add(a);
                if (!bNeg.isBottom()) rels.add(bNeg);
                if (rels.isEmpty()) rels = Collections.singletonList(c);
            } else {
                rels = PolyClpRelationBuilder.disequalitySplit(c, b, instrs, mIn, typing);
            }
            // A block guarded by an integer disequality (x != 0 / x != y) carries a
            // non-convex guard the per-transition denotation has to drop (a single
            // polyhedron cannot express !=), which loses a while(x!=t) loop's exit
            // bound. Emit the two convex halves as separate transitions instead — the
            // union is exactly the disequality (sound), and the backend ranks the two
            // sign-regions independently (e.g. |x| sign-split loops become provable).
            // Faithfulness of this call-free block relation for the non-termination
            // realizability check: EXACT iff every instruction denotes tightly. The
            // sign/disequality regions above all narrow the SAME instruction sequence
            // with a convex guard, so they share the block's exactness (a division
            // block is LOSSY in every region — the envelope is never functional).
            boolean exact = TransitionExactness.ofBlock(b, 0, instrs.size(), constLocals, fieldGhosts)
                    == TransitionExactness.Exactness.EXACT;
            for (PLPolyhedron rel : rels) {
                List<ItsLinearConstraint> guard = ItsConstraints.extract(rel, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
                for (BasicBlock s : succs) {
                    ItsLocation tgt = loc.get(s);
                    if (tgt != null) its.addTransition(new ItsTransition(src, tgt, guard, havoc, exact));
                }
            }
        }
    }

    /**
     * Entry-block functors of the callee at instruction {@code ci}, in the context
     * the call site induces (same actuals-cyclicity/sharing keying as clause #5).
     * One per concrete dispatch target (CHA, {@link CallTargetResolver#resolveAll});
     * empty if the callee is not a program method (open-world assumption).
     */
    private static List<String> resolveCalleeEntries(Method method, BasicBlock b, int ci,
            CallInstruction call, int n, int mIn,
            BytecodeCyclicityAnalysis.Result cyclicity, BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing, BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals, CallTargetResolver callResolver,
            java.util.Set<String> droppableCallees, java.util.Set<String> candidateSink,
            boolean skeleton, PreCall pre) {
        if (callResolver == null) return java.util.Collections.emptyList();
        // Pre-call operand-stack height: the full build reads it off the pre-call
        // composition's output frame; skeleton mode takes the identical value from the
        // typing analysis (both are the verifier's stack map at (b, ci)) without
        // touching Apron. The resolver args "S<argBase+k>" — and with them the derived
        // callee context names — are therefore byte-identical across the two modes.
        int mPre = skeleton
                ? typing.before(b, ci).stackCount()
                : preCall(pre, b, n, mIn, ci,
                        cyclicity, sharing, aliasing, typing, constLocals).getSo();
        int argc = call.getActualCount();
        int argBase = mPre - argc;
        if (argBase < 0) return java.util.Collections.emptyList();   // malformed frame
        List<String> resolverArgs = new ArrayList<String>();
        for (int k = 0; k < argc; k++) resolverArgs.add("S" + (argBase + k));
        // -Dbcterm.descentCtxValueNames (default OFF): name the actuals by the
        // cyclicity analysis's OWN value names (ClpPlExporter.valueNamedCallArgs)
        // so the derived callee context sees the NC facts the analysis states for
        // mid-block values — a cut callee's freshly pushed return (returnReaches),
        // a getfield chain off `this`. The positional "S<argBase+k>" names the
        // BLOCK-ENTRY slot at that height, under which those facts are invisible,
        // which is what dropped every call-graph-recursive descent to the DEFAULT
        // entry and let its non-strict getfields build recurrent sets (recover111
        // ventilation). Context discovery mirrors this naming
        // (discoverCallContexts), so the derived contexts are BUILT; any residual
        // mismatch still degrades to DEFAULT via descentCtxFallback (sound).
        // Skeleton mode takes the identical branch: stackBefore is a pure function
        // of the cyclicity fixpoint (no Apron), preserving the byte-identity
        // contract between the two modes. Read per call site, like
        // recursiveContSummary, so an in-process A/B can toggle it.
        if (Boolean.getBoolean("bcterm.descentCtxValueNames")) {
            List<String> named = ClpPlExporter.valueNamedCallArgs(cyclicity, b, ci, argc);
            if (named != null) resolverArgs = named;
        }
        try {
            List<String> entries = new ArrayList<String>();
            for (CallTarget t : callResolver.resolveAll(method, call, resolverArgs,
                    cyclicity.before(b, ci), sharing.before(b, ci))) {
                if (t == null || t.firstBlockFunctor == null) continue;
                // RaTI-backed clause-(6) drop, the sound analogue of the cTI-backed .pl
                // drop for callees cTI cannot certify (Diff.dif, domain=outside). A
                // callee whose DEFAULT (worst-case, all-inputs) sub-system RaTI proves
                // terminating can never diverge, so its divergent edge models an
                // infeasible execution: removing it keeps the ITS a sound over-
                // approximation and lets a straight-line caller (Diff.main) rank. The
                // candidate sink records every in-program callee so the driver knows
                // which DEFAULT sub-systems to certify (see Main#refineWithDivergentDrop).
                if (t.functorBase != null) {
                    if (candidateSink != null) candidateSink.add(t.functorBase);
                    if (droppableCallees.contains(t.functorBase)) continue;   // edge dropped
                }
                entries.add(t.firstBlockFunctor);
            }
            return entries;
        } catch (RuntimeException notResolvable) {
            // Resolution threw: we cannot enumerate dispatch targets, so no divergent
            // edge is emitted for this call — which, for a callee that IS loaded,
            // silently drops its potential divergence. That is unsound in principle;
            // log it so the suppression is visible rather than mistaken for the
            // documented open-world case (an unresolved/library callee).
            logger.warning("Call target resolution failed for " + call.getMethodName()
                    + " in " + method.getName() + " — divergent edge suppressed: "
                    + notResolvable);
            return java.util.Collections.emptyList();
        }
    }

    /**
     * Update vector for a call block's continuation edge: caller local {@code j}
     * keeps its pre-call path length (the representative of {@code cPre}'s output
     * {@code LO_j}) when the call cannot change it ({@link PolyCallComposition#localUnchanged}:
     * it does not share with any possibly-updated parameter,
     * {@link PolyCallComposition#updatedParams} — the heap-mutation set, NOT the
     * callee's syntactic stores); everything else (updated-sharing locals, the
     * consumed args, the unknown-length result) is havoced to a fresh output
     * variable. Sound: havoc over-approximates; a preserved local is one the
     * callee provably cannot reach or provably never mutates through.
     */
    private static List<ItsLinearExpression> continuationUpdates(BasicBlock b, int ci,
            int n, int mIn, int frameLocals, int frameStack,
            BytecodeCyclicityAnalysis.Result cyclicity, BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing, BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals, Program program,
            CyclicityEffects.Summary cycEffects, PreCall pre) {
        List<String> outVars = PolyClpRelationBuilder.outArgs(frameLocals, frameStack);   // LO.., SO..
        List<ItsLinearExpression> upd = exprs(outVars);            // default: havoc (self)
        try {
            CallInstruction call = (CallInstruction) PolyClpRelationBuilder.instrAt(b, ci);
            PLPolyhedron cPre = preCall(pre, b, n, mIn, ci,
                    cyclicity, sharing, aliasing, typing, constLocals);
            int mPre = cPre.getSo();
            int p = call.getParameterCount();
            int argc = call.getActualCount();
            int argBase = mPre - argc;
            if (argBase < 0) return upd;
            Sh sh = sharing != null ? sharing.before(b, ci) : null;
            Set<Integer> modParams = PolyCallComposition.updatedParams(program, call, cycEffects, argc);
            PolyToClp.Emitted emPre = PolyToClp.emit(cPre, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
            for (int j = 0; j < n && j < frameLocals; j++) {
                if (!PolyCallComposition.localUnchanged(j, modParams, sh, argBase, p)) continue;   // may change → havoc
                ItsLinearExpression e = reprExpr(emPre.repr(ItsVars.OUT_LOC + j));
                if (e != null) upd.set(j, e);                                  // preserved value
            }
            // Padding locals beyond this method's n are unused — preserve (LI_j) harmlessly.
            for (int j = n; j < frameLocals; j++) upd.set(j, ItsLinearExpression.variable(ItsVars.IN_LOC + j));
            // Operand-stack slots BELOW the consumed actuals (k < argBase) survive the
            // call: the call pops only the top `argc` slots and pushes its result above
            // them. A surviving slot keeps its pre-call path length unless it shares with
            // a mutated reference argument — exactly the CLP's b_cont(.. SI_k ..) threading.
            // Without this the recursion receiver loaded before a prelude <init> (e.g.
            // reverseAcc's `tail` before `new ListEx(head, acc)`) is havoced and the
            // well-founded spine decrease is lost. The result slot at argBase (non-void
            // call) and the consumed args stay havoced.
            for (int k = 0; k < argBase && k < frameStack; k++) {
                if (!PolyCallComposition.stackUnchanged(k, modParams, sh, argBase, p)) continue;   // may change → havoc
                ItsLinearExpression e = reprExpr(emPre.repr(ItsVars.OUT_STK + k));
                if (e != null) upd.set(frameLocals + k, e);                    // preserved value
            }
        } catch (RuntimeException keepHavoc) {
            return exprs(outVars);
        }
        return upd;
    }

    /** ITS expression for a PolyToClp representative: an input var or an integer, else {@code null}. */
    private static ItsLinearExpression reprExpr(String repr) {
        if (repr == null) return null;
        if (ItsVars.isInput(repr)) return ItsLinearExpression.variable(repr);
        try { return ItsLinearExpression.constant(Long.parseLong(repr)); }
        catch (NumberFormatException notInt) { return null; }
    }

    static List<ItsLinearExpression> exprs(List<String> vars) {
        List<ItsLinearExpression> e = new ArrayList<ItsLinearExpression>();
        for (String v : vars) e.add(ItsLinearExpression.variable(v));
        return e;
    }

    /**
     * Updates for a divergent-call transition (Def 53 clause 6) into the callee's
     * entry, over the global frame {@code (frameLocals, frameStack)}: the callee's
     * first {@code argc} input locals receive the actual arguments — the top
     * {@code argc} slots of the pre-call output stack {@code SO_argBase…} — exactly
     * as the CLP's {@code b_callee(SO…)} does. The remaining callee locals are havoced
     * (a fresh unconstrained variable each), and the callee's entry operand stack is
     * empty (0). Falls back to {@code havoc} if the actuals are not on the stack as
     * expected.
     *
     * <p><b>Why havoc, not 0 ({@code bcterm.havocCalleeLocals}, default on).</b> Binding
     * a non-actual callee local to 0 is sound only for a genuine uninitialised JVM local
     * (it is stored before it is loaded, so the 0 never reaches a use). It is UNSOUND for
     * a field-ghost local (a {@code this.f} counter promoted by {@link FieldGhostPromotion}):
     * that slot carries an externally-supplied field value, not an uninitialised local,
     * so pinning it to 0 makes the caller assume {@code f == 0} and can hide a callee's
     * field-driven divergence — a caller of a proven-non-terminating {@code while(f>0)}
     * method would then be wrongly proved TERMINATES. Havocing the non-actual local slots
     * (a fresh unconstrained variable, allowed on the RaTI/KoAT ITS path — unlike the cTI
     * CLP path, which forbids free variables in a call) is sound for termination (it
     * over-approximates the callee's entry states) and lossless for real uninitialised
     * locals (the free value is overwritten before any read), while restoring the
     * field-ghost's true unknown value. Only a slot that is <em>read before written</em>
     * on some path from the callee entry — i.e. a value the callee actually consumes
     * without an actual supplying it — can change a verdict; for a write-before-read local
     * havoc and 0 are indistinguishable. The entry operand stack stays 0 (a method starts
     * with an empty stack — exact, not an assumption). Set {@code -Dbcterm.havocCalleeLocals=false}
     * to restore the legacy zero-fill (for A/B only; it reintroduces the unsoundness).
     */
    /**
     * The pre-call composition {@code compose(b, n, mIn, 0, ci, ...)} of ONE call
     * instruction, computed at most once and shared by its consumers
     * (-Dbcterm.callPreCse, default OFF).
     *
     * <p>A call instruction folds that same prefix up to THREE times with literally
     * identical arguments: {@link #resolveCalleeEntries} (which only reads {@code getSo()}
     * and drops the polyhedron), the divergent-edge guard, and {@link #continuationUpdates}.
     * {@code PolyDenotations.compose} is a pure function of its arguments and memoises
     * nothing, so each call re-runs the whole Apron fold of instructions {@code 0..ci}.
     *
     * <p>Byte-identity: this is plain common-subexpression elimination inside one loop
     * iteration — same function, same arguments, therefore the same value; every consumer
     * is read-only (getSo / toLincons / PolyToClp.emit, no mutation and no dispose on this
     * path). It is NOT the refuted prefixCompose: no cache, no key, no cross-block or
     * cross-context retention — the holder dies with the call instruction that made it.
     * Lazy on purpose, so a call whose consumers all bail out early (null resolver,
     * skeleton mode) still composes exactly zero times, as before.
     */
    private static final class PreCall {
        private final BasicBlock b; private final int n, mIn, ci;
        private final BytecodeCyclicityAnalysis.Result cyclicity;
        private final BytecodeSharingAnalysis.Result sharing;
        private final BytecodeAliasingAnalysis.Result aliasing;
        private final BytecodeTypeAnalysis.Result typing;
        private final Map<Integer, Integer> constLocals;
        private PLPolyhedron value;

        PreCall(BasicBlock b, int n, int mIn, int ci,
                BytecodeCyclicityAnalysis.Result cyclicity, BytecodeSharingAnalysis.Result sharing,
                BytecodeAliasingAnalysis.Result aliasing, BytecodeTypeAnalysis.Result typing,
                Map<Integer, Integer> constLocals) {
            this.b = b; this.n = n; this.mIn = mIn; this.ci = ci;
            this.cyclicity = cyclicity; this.sharing = sharing; this.aliasing = aliasing;
            this.typing = typing; this.constLocals = constLocals;
        }

        PLPolyhedron get() {
            if (value == null)
                value = PolyDenotations.compose(b, n, mIn, 0, ci,
                        cyclicity, sharing, aliasing, typing, constLocals);
            return value;
        }
    }

    /** The shared pre-call composition when CSE is on, a fresh one otherwise (identical value). */
    private static PLPolyhedron preCall(PreCall pre, BasicBlock b, int n, int mIn, int ci,
            BytecodeCyclicityAnalysis.Result cyclicity, BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing, BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals) {
        if (pre != null) return pre.get();
        return PolyDenotations.compose(b, n, mIn, 0, ci,
                cyclicity, sharing, aliasing, typing, constLocals);
    }

    private static List<ItsLinearExpression> divergentCallUpdates(
            PLPolyhedron cPre, CallInstruction call, int frameLocals, int frameStack,
            List<ItsLinearExpression> havoc) {
        int argc = call.getActualCount();
        int argBase = cPre.getSo() - argc;
        if (argBase < 0) return havoc;
        boolean havocLocals = Boolean.parseBoolean(
                System.getProperty("bcterm.havocCalleeLocals", "true"));
        // Actual k (in operand-stack order) lands in the callee's JVM local slot
        // calleeArgSlots()[k] — NOT slot k: a cat-2 (long/double) parameter occupies
        // two slots and shifts every later parameter (audit U5). Slots with no actual
        // (a cat-2 high half, or an uninitialised/field-ghost local) are havoced.
        int[] argSlots = call.calleeArgSlots();
        Map<Integer, Integer> slotToActual = new LinkedHashMap<Integer, Integer>();
        for (int k = 0; k < argc; k++) slotToActual.put(argSlots[k], k);
        List<ItsLinearExpression> upd = new ArrayList<ItsLinearExpression>();
        for (int slot = 0; slot < frameLocals; slot++) {
            Integer k = slotToActual.get(slot);
            upd.add(k != null ? ItsLinearExpression.variable(ItsVars.OUT_STK + (argBase + k))
                    : havocLocals ? havoc.get(slot)
                              : ItsLinearExpression.constant(0));
        }
        for (int k = 0; k < frameStack; k++) upd.add(ItsLinearExpression.constant(0));
        return upd;
    }

    /**
     * Adds the {@link PolyClpRelationBuilder#DIVERGE_FUNCTOR} location and its
     * unconditional self-loop to {@code its} (idempotent guard on the location set).
     * Any predecessor edge into it is therefore a non-terminating path.
     */
    static void addDivergentSink(IntegerTransitionSystem its, int frameLocals, int frameStack) {
        // Guard on the self-LOOP, not the location: a divergent edge into the sink
        // already registers the location (addTransition records endpoints), so a
        // location-presence check would skip adding the loop that makes it diverge.
        for (ItsTransition t : its.transitions()) {
            if (PolyClpRelationBuilder.DIVERGE_FUNCTOR.equals(t.source().name())) return;
        }
        ItsLocation sink = new ItsLocation(PolyClpRelationBuilder.DIVERGE_FUNCTOR,
                PolyClpRelationBuilder.headArgs(frameLocals, frameStack));
        its.addLocation(sink);
        its.addTransition(new ItsTransition(sink, sink,
                Collections.<ItsLinearConstraint>emptyList(),
                exprs(PolyClpRelationBuilder.outArgs(frameLocals, frameStack))));
    }
}
