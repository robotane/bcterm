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

import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.aliasing.BytecodeAliasingAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityEffects;
import fr.univreunion.bcterm.analysis.cyclicity.NC;
import fr.univreunion.bcterm.analysis.pathlength.ExtendPL;
import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.analysis.pathlength.PathLengthDenotation;
import fr.univreunion.bcterm.analysis.pathlength.Unchanged;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.sharing.Sh;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis.Ty;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis.TypeFrame;
import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.ItsLinearConstraint;
import fr.univreunion.bcterm.its.ItsLinearExpression;
import fr.univreunion.bcterm.its.ItsLocation;
import fr.univreunion.bcterm.its.ItsTransition;
import fr.univreunion.bcterm.its.ItsVars;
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
import fr.univreunion.bcterm.bytecode.OpaqueUnaryInstruction;
import fr.univreunion.bcterm.bytecode.CatchInstruction;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.ConditionalOperand;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.StackShuffleInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTarget;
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
 */
public final class PolyClpRelationBuilder {

    private static final java.util.logging.Logger logger =
            java.util.logging.Logger.getLogger(PolyClpRelationBuilder.class.getName());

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
        EmitCtx ctx = new EmitCtx(cfg, stackAt, predecessorCounts(cfg), entry, n,
                methodNonVoid, mName, context, cyclicity, sharing, aliasing, typing,
                constantIntLocals(cfg, entry), cycEffects, entryVn, options);
        for (BasicBlock block : blocks) {
            Integer mIn = stackAt.get(block);
            if (mIn == null) continue;
            if (ctx.isInlinable(block)) continue;   // inlined into its predecessor's edge
            buildBlock(result, program, method, mName, block, cfg, n, mIn.intValue(),
                    stackAt, looping.contains(block), methodNonVoid,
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
     */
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

        String mName = method.functorBase();
        CFG cfg = method.getCfg();
        List<BasicBlock> blocks = cfg.getBlocks();
        if (blocks.isEmpty()) return;

        int n = maxLocals(method, initLocals);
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
        Map<BasicBlock, Integer> stackAt = stackDepths(cfg, entry, typing);
        Map<Integer, Integer> constLocals = constantIntLocals(cfg, entry);
        // Value numbering + loop membership for the composed-call continuation guard
        // (composedCallContinuation), mirroring buildBlock's EmitCtx.
        Map<BasicBlock, ReturnSummaries.Vn> entryVn =
                ReturnSummaries.valueNumbering(cfg, entry, n, stackAt);
        Set<BasicBlock> onCycle = blocksOnCycle(cfg);

        List<String> stateVars = headArgs(frameLocals, frameStack);
        List<ItsLinearExpression> havoc = exprs(outArgs(frameLocals, frameStack));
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

            if (hasEffectiveCall(b, fieldGhosts)) {
                int firstCall = -1;
                for (int ci = 0; ci < instrs.size(); ci++) {
                    if (instrs.get(ci) instanceof CallInstruction) { firstCall = ci; break; }
                }
                // Connect each call to its callee's entry IN THE CALL-SITE CONTEXT.
                for (int ci = 0; ci < instrs.size(); ci++) {
                    if (!(instrs.get(ci) instanceof CallInstruction)) continue;
                    CallInstruction call = (CallInstruction) instrs.get(ci);
                    // Divergent call (Def 53 clause 6), one transition PER dispatch
                    // target: a virtual call reaches any concrete override (CHA,
                    // resolveCalleeEntries), so each implementation's (possibly
                    // diverging) subsystem is entered — a single edge to the abstract
                    // declared method would model the call as a terminating sink.
                    List<String> calleeEntries = resolveCalleeEntries(method, b, ci, call, n, mIn,
                            cyclicity, sharing, aliasing, typing, constLocals, callResolver,
                            droppableCallees, candidateSink);
                    if (!calleeEntries.isEmpty()) {
                        // Bind the callee's entry arguments to the actual call arguments
                        // — exactly the CLP's b_callee(SO_argBase…). Without this the
                        // recursive descent (e.g. reverse on the tail) loses its
                        // decreasing argument and no ranking can prove it. The pre-call
                        // composition is the guard so the actuals (SO slots) are tied to
                        // the caller state. Same guard/binding for every target.
                        PLPolyhedron cPre = compose(b, n, mIn, 0, ci,
                                cyclicity, sharing, aliasing, typing, constLocals);
                        List<ItsLinearConstraint> argGuard =
                                ItsConstraints.extract(cPre, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
                        List<ItsLinearExpression> argBind = divergentCallUpdates(
                                cPre, call, frameLocals, frameStack, havoc);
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
                List<ItsLinearExpression> contUpd = havoc;
                List<ItsLinearConstraint> contGuard = noGuard;
                int otherCalls = 0;
                for (BytecodeInstruction in : instrs) if (in instanceof CallInstruction) otherCalls++;
                if (firstCall >= 0 && otherCalls == 1) {
                    PLPolyhedron whole = onCycle.contains(b)
                            ? composedCallContinuation(program, method, b, firstCall, n, mIn,
                                    true, cyclicity, sharing, aliasing, typing, constLocals,
                                    cycEffects, entryVn, returnSummaries, callResolver, context)
                            : null;
                    if (whole != null) {
                        contGuard = ItsConstraints.extract(whole, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
                        contUpd = havoc;
                    } else {
                        contUpd = continuationUpdates(b, firstCall, n, mIn, frameLocals, frameStack,
                                cyclicity, sharing, aliasing, typing, constLocals, program);
                    }
                }
                for (BasicBlock s : succs) {
                    ItsLocation tgt = loc.get(s);
                    if (tgt != null) its.addTransition(new ItsTransition(src, tgt, contGuard, contUpd));
                }
                continue;
            }

            if (succs.isEmpty()) continue;                          // terminal: trivially terminating
            PLPolyhedron c = compose(b, n, mIn, 0, instrs.size(),
                    cyclicity, sharing, aliasing, typing, constLocals, false, fieldGhosts);
            // Constant-divisor integer division (x = x / c, c ≥ 2): the truncation
            // envelope is loose by (c-1) at the boundary, so it admits x' = x at x = 1
            // and cannot rank a halving loop. The FLOOR envelope ranks it but is sound
            // only for a non-negative dividend. Split the block on the dividend's sign:
            // region A (dividend ≥ 0) carries the tight floor relation, region B
            // (dividend ≤ -1) the sound truncation relation. The union is exactly idiv
            // (sound + complete); a `while (x>0) x/=c` loop has only region A feasible
            // and ranks by x. dDiv = the input-local slot the dividend reads, or -1.
            int dDiv = divSignSplitLocal(b, instrs, constLocals);
            List<PLPolyhedron> rels;
            if (dDiv >= 0) {
                PLPolyhedron floorRel = compose(b, n, mIn, 0, instrs.size(),
                        cyclicity, sharing, aliasing, typing, constLocals, true, fieldGhosts);
                rels = new ArrayList<PLPolyhedron>(2);
                PLPolyhedron a = floorRel.meetInputLocalNonNeg(dDiv);   // dividend ≥ 0: floor
                PLPolyhedron bNeg = c.meetInputLocalNeg(dDiv);          // dividend ≤ -1: truncation
                if (!a.isBottom()) rels.add(a);
                if (!bNeg.isBottom()) rels.add(bNeg);
                if (rels.isEmpty()) rels = Collections.singletonList(c);
            } else {
                rels = disequalitySplit(c, b, instrs, mIn, typing);
            }
            // A block guarded by an integer disequality (x != 0 / x != y) carries a
            // non-convex guard the per-transition denotation has to drop (a single
            // polyhedron cannot express !=), which loses a while(x!=t) loop's exit
            // bound. Emit the two convex halves as separate transitions instead — the
            // union is exactly the disequality (sound), and the backend ranks the two
            // sign-regions independently (e.g. |x| sign-split loops become provable).
            for (PLPolyhedron rel : rels) {
                List<ItsLinearConstraint> guard = ItsConstraints.extract(rel, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
                for (BasicBlock s : succs) {
                    ItsLocation tgt = loc.get(s);
                    if (tgt != null) its.addTransition(new ItsTransition(src, tgt, guard, havoc));
                }
            }
        }
    }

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
    private static List<PLPolyhedron> disequalitySplit(PLPolyhedron c, BasicBlock b,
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
     * store, see {@link #topConstOperand}) and slot {@code d} never written ({@code store}
     * / {@code iinc}) before the division, so the input local {@code li_d} equals the
     * dividend value at the {@code idiv}. The caller then guards the floor region by
     * {@code li_d ≥ 0} — sound precisely because that is when {@code idiv} is floor.
     */
    private static int divSignSplitLocal(BasicBlock b, List<BytecodeInstruction> instrs,
            Map<Integer, Integer> constLocals) {
        int di = -1;
        for (int i = 0; i < instrs.size(); i++) {
            if (instrs.get(i) instanceof DivInstruction) {
                if (di >= 0) return -1;                 // more than one division — bail
                di = i;
            }
        }
        if (di < 2) return -1;
        Integer c = topConstOperand(b, di, constLocals);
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
            java.util.Set<String> droppableCallees, java.util.Set<String> candidateSink) {
        if (callResolver == null) return java.util.Collections.emptyList();
        PLPolyhedron cPre = compose(b, n, mIn, 0, ci, cyclicity, sharing, aliasing, typing, constLocals);
        int mPre = cPre.getSo();
        int argc = call.getActualCount();
        int argBase = mPre - argc;
        if (argBase < 0) return java.util.Collections.emptyList();   // malformed frame
        List<String> resolverArgs = new ArrayList<String>();
        for (int k = 0; k < argc; k++) resolverArgs.add("S" + (argBase + k));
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
     * {@code LO_j}) when the call cannot change it ({@link #localUnchanged}: it
     * does not share with any modified parameter); everything else (modified
     * locals, the consumed args, the unknown-length result) is havoced to a fresh
     * output variable. Sound: havoc over-approximates; a preserved local is one the
     * callee provably cannot reach.
     */
    private static List<ItsLinearExpression> continuationUpdates(BasicBlock b, int ci,
            int n, int mIn, int frameLocals, int frameStack,
            BytecodeCyclicityAnalysis.Result cyclicity, BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing, BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals, Program program) {
        List<String> outVars = outArgs(frameLocals, frameStack);   // LO.., SO..
        List<ItsLinearExpression> upd = exprs(outVars);            // default: havoc (self)
        try {
            CallInstruction call = (CallInstruction) instrAt(b, ci);
            PLPolyhedron cPre = compose(b, n, mIn, 0, ci, cyclicity, sharing, aliasing, typing, constLocals);
            int mPre = cPre.getSo();
            int p = call.getParameterCount();
            int argc = call.getActualCount();
            int argBase = mPre - argc;
            if (argBase < 0) return upd;
            Sh sh = sharing != null ? sharing.before(b, ci) : null;
            Set<Integer> modParams = modifiedParams(program, call, p);
            PolyToClp.Emitted emPre = PolyToClp.emit(cPre, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
            for (int j = 0; j < n && j < frameLocals; j++) {
                if (!localUnchanged(j, modParams, sh, argBase, p)) continue;   // may change → havoc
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
                if (!stackUnchanged(k, modParams, sh, argBase, p)) continue;   // may change → havoc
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

    private static List<ItsLinearExpression> exprs(List<String> vars) {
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

    private static boolean containsCall(BasicBlock b) {
        for (BytecodeInstruction in : b.getInstructions()) {
            if (in instanceof CallInstruction) return true;
        }
        return false;
    }

    /**
     * Whether {@code b} contains a call that is NOT a promoted trivial accessor (a key
     * in {@code fieldGhosts}). A block whose every call is an accessor-ghost call has
     * no effective call: it routes through the call-free composition, where {@code
     * denot} turns each getter/setter into the field-counter ghost read/write
     * ({@link AccessorFieldGhostPromotion}). With no accessor promotion the map holds
     * no call keys, so this is exactly {@link #containsCall}.
     */
    private static boolean hasEffectiveCall(BasicBlock b,
            Map<BytecodeInstruction, Integer> fieldGhosts) {
        for (BytecodeInstruction in : b.getInstructions()) {
            if (in instanceof CallInstruction && !fieldGhosts.containsKey(in)) return true;
        }
        return false;
    }

    /** {@code RET} is the path length of a non-void method's return value. */
    private static final String RET = "RET";

    /**
     * Opt-in (Def 50/51): encode a call by baking the callee's body summary into
     * the divergent clause (6) when the callee is certified universally terminating
     * (see {@link #droppableCallees}). This is the sound cTI analogue of BinTerm's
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
    private static List<String> withRet(List<String> args, boolean nonVoid) {
        if (!nonVoid) return args;
        List<String> a = new ArrayList<String>(args);
        a.add(RET);
        return a;
    }

    /**
     * Blocks that lie on a CFG cycle (a block that can reach itself through
     * successor edges). Used to decide whether a call block's post-call tail
     * belongs to a loop: only then is a putfield growth bound over an
     * unknown-length value suppressed (see {@link #composeTail}).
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

    // =========================================================================
    // Per-block clause generation
    // =========================================================================

    private static void buildBlock(List<ClpPlClause> result, Program program,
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
            PLPolyhedron c = compose(block, n, mIn, 0, instrs.size(),
                    cyclicity, sharing, aliasing, typing, ctx.constLocals);
            List<String> head = withRet(headArgs(n, mIn), methodNonVoid);
            // Disequality split (uniform with the ITS path, addMethodToIts): a guard
            // block leading with an integer != emits its two convex halves so the CLP
            // export (cTI/BinTerm) gets the SAME precision context as the ITS export
            // (RaTI). A single-predecessor guard block is inlined instead — split there
            // in emitEdge. Non-guard blocks return [c] (unchanged).
            Set<BasicBlock> succs = cfg.successorsOf(block);
            for (PLPolyhedron rel : disequalitySplit(c, block, instrs, mIn, typing)) {
                emitRelationClauses(result, functor, head, rel, succs, ctx);
            }
            return;
        }

        // --- call-starting / call-containing block ---
        PLPolyhedron cPre = compose(block, n, mIn, 0, callIdx,
                cyclicity, sharing, aliasing, typing, ctx.constLocals);
        int mPre = cPre.getSo();
        CallInstruction call = (CallInstruction) instrs.get(callIdx);
        int p = call.getParameterCount();
        // Slots the call consumes: p params, plus a receiver unless static. Using
        // p+1 for a static call shifts every later slot by one (the LinkedList.size
        // `invokestatic access$000` crash).
        int argc = call.getActualCount();
        int argBase = mPre - argc;

        List<String> head = withRet(headArgs(n, mIn), methodNonVoid);
        PolyToClp.Emitted emPre = PolyToClp.emit(cPre, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
        boolean calleeNonVoid = !"void".equals(call.getReturnType());

        // Actual-argument variables (top `argc` of the pre-call output stack),
        // compacted to their representatives.
        List<String> calleeArgs = new ArrayList<String>();
        for (int k = 0; k < argc; k++) calleeArgs.add(emPre.repr(ItsVars.OUT_STK + (argBase + k)));
        int calleeN = calleeMaxLocals(program, call);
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
        boolean composedCall = isOnlyCall(instrs, callIdx);

        // Clause (6) of Def 53 — DIVERGENT call, emitted PER dispatch target. A call
        // enters the callee's first block directly, so a non-terminating callee makes
        // the caller non-terminating. The paper keeps this clause always and proves the
        // callee's SCC separately with BinTerm; we use cTI, which conflates SCCs and
        // cannot rank a loop whose body holds this (free-variable) callee atom. So — as
        // the sound cTI analogue of BinTerm's per-SCC ranking — we DROP clause (6) for a
        // callee certified universally terminating ({@link #droppableCallees}): it can
        // never be a source of divergence, so the obligation is vacuous and removing it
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
                && actualsAcyclic(cyclicity, block, callIdx, argc);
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
            PLPolyhedron whole = composedCallContinuation(program, method, block, callIdx,
                    n, mIn, blockInLoop, cyclicity, sharing, aliasing, typing,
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

    /**
     * The post-call continuation relation of a single-call ("composed") block:
     * {@code compose(prefix) ; extend^PL(call) ; composeTail(post-call)}. This is
     * exactly the polyhedron {@link #buildBlock} emits as the Def 53 clause-(5)
     * composed-call CLP clause — the faithful model that carries a post-call
     * getfield decrease (e.g. {@code cursor = cursor.next} in {@code Sharing.expand},
     * giving {@code LI2 - LO2 - 1 >= 0}).
     *
     * <p>Factored out so {@link #addMethodToIts} reuses the IDENTICAL composition
     * — same precise share sets ({@link ReturnSummaries#modifiedParams}), value-
     * numbering aliases ({@link #callSiteVn}) and callee summary — instead of an
     * ad-hoc reimplementation that would drop the decrease (a disjoint actual must
     * keep its caller's cursor decrease while a sharing one is havoced; getting
     * {@code modParams}/aliases wrong loses that). The ITS continuation edge then
     * extracts its guard from this relation, surfacing the strict decrease the
     * ranker needs. Returns {@code null} on a malformed frame (caller falls back).
     */
    private static PLPolyhedron composedCallContinuation(Program program, Method method,
            BasicBlock block, int callIdx, int n, int mIn, boolean blockInLoop,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals,
            CyclicityEffects.Summary cycEffects,
            Map<BasicBlock, ReturnSummaries.Vn> entryVn,
            Map<String, PLPolyhedron> returnSummaries,
            CallTargetResolver callResolver, ClpPlContext context) {
        List<BytecodeInstruction> instrs = block.getInstructions();
        PLPolyhedron cPre = compose(block, n, mIn, 0, callIdx,
                cyclicity, sharing, aliasing, typing, constLocals);
        int mPre = cPre.getSo();
        CallInstruction call = (CallInstruction) instrs.get(callIdx);
        int p = call.getParameterCount();
        int argc = call.getActualCount();
        int argBase = mPre - argc;
        if (argBase < 0) return null;                  // malformed frame
        boolean calleeNonVoid = !"void".equals(call.getReturnType());

        List<String> resolverArgs = new ArrayList<String>();
        for (int k = 0; k < argc; k++) resolverArgs.add("S" + (argBase + k));
        CallTarget target = callResolver.resolve(method, call, resolverArgs,
                cyclicity.before(block, callIdx), sharing.before(block, callIdx));
        PLPolyhedron summary = returnSummaries == null ? null
                : returnSummaries.get(target.methodFunctor);
        // No loaded body (external JDK callee): fall back to a hand-authored
        // library summary when one is recognised, before the conservative ⊤.
        if (summary == null) summary = JdkSummaries.summaryFor(call);

        // Heap-mutation set of the callee. The cyclicity summary is keyed by bare
        // method name and merges same-named loaded methods (a sound union for a
        // RESOLVED callee). For an EXTERNAL callee, though, a loaded homonym's
        // mutation set is NOT an over-approximation of the unknown method's effects —
        // attributing a loaded `foo`'s "mutates nothing" to an external `Lib.foo`
        // would keep caller survivors (US/UL) the real callee may have grown (audit
        // S2). So an unresolved callee gets the conservative "every actual may be
        // mutated".
        Set<Integer> modParams;
        if (lookup(program, call) != null) {
            modParams = ReturnSummaries.modifiedParams(cycEffects, call.getMethodName(), argc - 1);
        } else {
            // External callee: a recognised JDK observer mutates nothing (so caller
            // locals survive the call — preserving a loop's iterator/counter), and
            // Iterator.next() mutates only its receiver; an unrecognised external
            // callee stays at the conservative "every actual may be mutated".
            Set<Integer> jdk = JdkSummaries.modifiedParams(call);
            modParams = jdk != null ? jdk : allBelow(argc);
        }
        ReturnSummaries.Vn vnAtCall = callSiteVn(entryVn, n, block, callIdx, mIn);
        int xStack = mPre - argc;
        Map<Integer, Integer> stackAliases = vnAtCall.stackAliases(xStack, argc - 1);
        Map<Integer, Integer> localAliases = vnAtCall.localAliases(xStack, argc - 1);
        Sh shAtCallSite = sharing != null ? sharing.before(block, callIdx) : null;
        // A local that definitely holds an array survives the call regardless of
        // sharing: an array's path-length is its (immutable) length, which no callee
        // can change. Excluding it from the share set keeps an `i < args.length`
        // bound loop-invariant across a body call (LinkedList.main).
        Set<Integer> arrayBacked = arrayBackedLocals(method);
        Set<Integer> localShares = new LinkedHashSet<Integer>();
        for (int j = 0; j < n; j++) {
            if (!arrayBacked.contains(j)
                    && !localUnchanged(j, modParams, shAtCallSite, argBase, p)) localShares.add(j);
        }
        Set<Integer> stackShares = new LinkedHashSet<Integer>();
        for (int k = 0; k < xStack; k++) {
            if (!stackUnchanged(k, modParams, shAtCallSite, argBase, p)) stackShares.add(k);
        }

        PLPolyhedron composed = composeCallArgc(cPre, n, argc, calleeNonVoid, summary,
                modParams, stackShares, localShares, stackAliases, localAliases);
        PLPolyhedron tail = composeTail(block, n, composed.getSo(),
                callIdx + 1, instrs.size(), blockInLoop,
                cyclicity, sharing, aliasing, typing, constLocals);
        PLPolyhedron result = composed.seqCompose(tail);
        composed.dispose();   // owned, dead after seqCompose copies it
        tail.dispose();
        return result;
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

    // =========================================================================
    // Composition of a run of (non-call) instructions into one polyhedron
    // =========================================================================

    private static PLPolyhedron compose(BasicBlock block, int n, int mIn,
            int from, int to,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals) {
        return compose(block, n, mIn, from, to, cyclicity, sharing, aliasing, typing,
                constLocals, false, java.util.Collections.<BytecodeInstruction, Integer>emptyMap());
    }

    /**
     * As {@link #compose}, with {@code divFloorPos} threaded to every instruction's
     * {@link #denot} so a constant-divisor {@code idiv} uses the tight FLOOR envelope
     * (only the dividend ≥ 0 region of the sign-split passes {@code true}), and
     * {@code fieldGhosts} mapping promoted get/putfield instructions to their ghost
     * local ({@link FieldGhostPromotion}).
     */
    private static PLPolyhedron compose(BasicBlock block, int n, int mIn,
            int from, int to,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals, boolean divFloorPos,
            Map<BytecodeInstruction, Integer> fieldGhosts) {

        TypeFrame tf = typing != null ? typing.before(block, from) : null;
        // Definite-aliasing equalities (Def 36) are NOT injected. The must-alias
        // analysis is now sound at join points (see BytecodeAliasingAnalysis: the
        // store/inc kill, so `cursor ≡ this` no longer survives `cursor = cursor.next`
        // at a loop head), so injecting them WOULD be sound. But doing so is a net
        // loss in this pipeline: it emits an l_j^i = l_k^i / s_j^i = s_k^i equality
        // for every definite alias — including the many transient `dup` stack aliases
        // — which bloats the CLP that PolyToClp's compaction works to keep small and
        // makes the affine backend time out (e.g. ListEx.main 120s), with no verdict gain on the
        // corpus. Left off pending a selective injection (loop-carried locals only).
        AliasingState al = null;
        PLPolyhedron c = identity(n, mIn, tf, al);
        int m = mIn;
        for (int i = from; i < to; i++) {
            PLPolyhedron d = denot(block, instrAt(block, i), i, n, m, true,
                    cyclicity, sharing, typing, constLocals, divFloorPos, fieldGhosts);
            // seqCompose copies both operands, so the previous accumulator and this
            // per-instruction relation are dead afterwards: free their native backing
            // now rather than leaving a chain of them for the GC's Cleaner.
            PLPolyhedron prev = c;
            c = c.seqCompose(d);
            prev.dispose();
            d.dispose();
            m = d.getSo();
        }
        return c;
    }

    // =========================================================================
    // Def 50/51 call composition (extend^PL) — groundwork for baking callee
    // summaries into the block polyhedron instead of CLP delegation.
    // =========================================================================

    /**
     * Bakes a callee's body summary into the caller's running block relation via
     * {@code extend^PL} (Def 44) — the Def 50/51 alternative to the CLP delegation
     * (clause 5 {@code m_callee} + the {@code _ft} split) used by {@link #callBlock}.
     *
     * <p>Given {@code state}, the block relation up to (but excluding) a call whose
     * {@code p+1} actuals occupy the top of {@code state}'s output stack, returns
     * {@code state ;^PL extend^PL(summary)} — one polyhedron whose output frame
     * ({@code n} locals + {@code x+so_c} stack, with {@code x} the non-argument
     * stack depth) already carries the call's <em>result path length</em>, the
     * value the {@code _ft} delegation path leaves free. When the summary is
     * unavailable / ⊤ / shape-mismatched the conservative {@code extend^PL} is used
     * (result unconstrained but sound), exactly as {@link ReturnSummaries} does
     * inside its own fixpoint.
     *
     * <p>Pure and side-effect free. This {@code p}-arity façade is exercised by
     * {@code ComposeCallTest}; its arity-explicit core {@link #composeCallArgc} is
     * the <em>live</em> ITS call composition ({@link #composedCallContinuation}, the
     * post-call continuation of a cyclic call block). It mirrors the call branch of
     * {@code ReturnSummaries.applyBlock} so the builder path and the summary fixpoint
     * share one faithful composition. (Only the dead legacy {@code build()} does not
     * use it.)
     *
     * @param state         block relation up to the call (output stack ≥ {@code p+1})
     * @param n             caller local count ({@code l_q})
     * @param p             callee parameter count (excludes the receiver)
     * @param calleeNonVoid whether the callee returns a value
     * @param calleeSummary callee body summary {@code PL_{p+1,0→·,so_c}}, or {@code null}
     * @param modified      callee param indices the callee writes ({@code store k})
     * @param stackAliases  definite caller-stack→param aliases (MSA / MSA-out)
     * @param localAliases  definite caller-local→param aliases (MLA / MLA-out)
     * @return the post-call block relation, or {@code state} if the frame is malformed
     */
    public static PLPolyhedron composeCall(
            PLPolyhedron state, int n, int p, boolean calleeNonVoid,
            PLPolyhedron calleeSummary,
            Set<Integer> modified,
            Map<Integer, Integer> stackAliases,
            Map<Integer, Integer> localAliases) {
        // Receiver-call façade: a virtual/special call consumes p+1 actuals (this
        // + p params). Delegates to the arity-explicit core. Pins the public Def 44
        // contract the ComposeCallTest suite exercises.
        return composeCallArgc(state, n, p + 1, calleeNonVoid, calleeSummary,
                modified, stackAliases, localAliases);
    }

    /**
     * Arity-explicit {@code extend^PL} call composition: {@code argc} is the exact
     * number of actuals the call consumes (p+1 for a virtual/special call, p for a
     * static one — no receiver). Generalises {@link #composeCall} so the static
     * loop-with-call traversals (FactSumList.factSum → fact, LinkedList.size →
     * access$000) compose into a single self-recursive predicate instead of the
     * {@code _ft} split that the affine level mapping cannot rank.
     *
     * <p>The callee's {@code argc} inputs map to {@code li0..li_{argc-1}}; param
     * indices in {@code modified}/{@code *Aliases} are in this 0-based actual order
     * (the receiver, when present, is index 0), matching {@link #modifiedParams}.
     */
    static PLPolyhedron composeCallArgc(
            PLPolyhedron state, int n, int argc, boolean calleeNonVoid,
            PLPolyhedron calleeSummary,
            Set<Integer> modified,
            Map<Integer, Integer> stackAliases,
            Map<Integer, Integer> localAliases) {
        // Worst-case share sets (every caller slot may share a modified param) —
        // the conservative default used by the public façade and the summary
        // fixpoint. The builder's clause-(5) path supplies PRECISE share sets from
        // the sharing analysis via the overload below (so a disjoint actual keeps
        // its caller's cursor decrease — Example 1 vs 2).
        int x = state.getSo() - argc;
        Set<Integer> stackShares = modified.isEmpty()
                ? Collections.<Integer>emptySet() : allBelow(Math.max(x, 0));
        Set<Integer> localShares = modified.isEmpty()
                ? Collections.<Integer>emptySet() : allBelow(n);
        return composeCallArgc(state, n, argc, calleeNonVoid, calleeSummary, modified,
                stackShares, localShares, stackAliases, localAliases);
    }

    /**
     * Arity-explicit {@code extend^PL} with caller-supplied share sets. A caller
     * variable preserves its path length (US/UL fires) unless it is in the
     * corresponding share set — the slots the sharing analysis says MAY reach a
     * modified parameter. Definite aliases of modified params still inherit the
     * param's grown output length (MSA-out/MLA-out), regardless of the share sets.
     */
    static PLPolyhedron composeCallArgc(
            PLPolyhedron state, int n, int argc, boolean calleeNonVoid,
            PLPolyhedron calleeSummary,
            Set<Integer> modified,
            Set<Integer> stackShares, Set<Integer> localShares,
            Map<Integer, Integer> stackAliases,
            Map<Integer, Integer> localAliases) {
        int m = state.getSo();
        int x = m - argc;
        if (x < 0) return state;            // malformed frame: leave unchanged (sound)
        int csc = calleeNonVoid ? 1 : 0;
        // ExtendPL's `p` argument means "callee has p+1 inputs / param indices 0..p".
        // For argc actuals that is pEff = argc - 1 — there is no receiver-specific
        // logic inside ExtendPL, so a static call (argc = p) and a virtual call
        // (argc = p+1) share the same composition with the right pEff.
        int pEff = argc - 1;

        boolean usable = calleeSummary != null
                && calleeSummary.getLi() == argc
                && calleeSummary.getSo() == csc
                && !calleeSummary.isTop()
                && !calleeSummary.isBottom();
        // Even without a usable summary (⊤/⊥/unknown callee) we still apply the
        // aliasing-aware extend with a ⊤ body: a heap-mutating callee's growth must
        // reach its caller-aliased variables (MSA-out) and its may-share variables
        // must be havoced — dropping that (plain ⊤ extend) is what made a diverging
        // traversal spuriously rankable. The ⊤ body carries argc unconstrained
        // output locals so the MSA-out/MLA-out constraints (which reference the
        // callee param-output locals Tl_k, k < argc) have variables to bind — with
        // a 0-output-local ⊤ they would reference a non-existent variable (Apron
        // "no such variable"). Unconstrained Tl_k = the aliased var's new length is
        // unknown, which is the sound worst case.
        PLPolyhedron body = usable ? calleeSummary : PLPolyhedron.top(argc, 0, argc, csc);
        // The aliasing extend needs the body's param-output locals; if a summary
        // unexpectedly lacks them, fall back to the no-alias conservative extend.
        PLPolyhedron callT = body.getLo() >= argc
                ? ExtendPL.of(n, x, pEff, body, modified,
                        stackShares, localShares, stackAliases, localAliases)
                : ExtendPL.of(n, x, pEff, body);
        return state.seqCompose(callT);
    }

    /** {@code {0, 1, …, bound-1}}. */
    private static Set<Integer> allBelow(int bound) {
        Set<Integer> s = new LinkedHashSet<Integer>();
        for (int i = 0; i < bound; i++) s.add(Integer.valueOf(i));
        return s;
    }

    /**
     * Definite-alias (value-numbering) frame at a call site: the block's entry
     * names advanced over the instructions preceding the call, so two slots holding
     * the same value share a name (the MSA/MLA/MSA-out source for {@code extend^PL}).
     * Falls back to an all-distinct frame when no entry numbering is available.
     */
    private static ReturnSummaries.Vn callSiteVn(EmitCtx ctx, BasicBlock block,
            int callIdx, int mIn) {
        return callSiteVn(ctx.entryVn, ctx.n, block, callIdx, mIn);
    }

    /** Value-numbering frame just before {@code callIdx}, from a raw entry-Vn map. */
    private static ReturnSummaries.Vn callSiteVn(Map<BasicBlock, ReturnSummaries.Vn> entryVn,
            int n, BasicBlock block, int callIdx, int mIn) {
        ReturnSummaries.Vn base = entryVn != null ? entryVn.get(block) : null;
        ReturnSummaries.Vn vn = base != null ? base.copy() : new ReturnSummaries.Vn(n, mIn);
        List<BytecodeInstruction> instrs = block.getInstructions();
        for (int i = 0; i < callIdx && i < instrs.size(); i++) vn.apply(instrs.get(i));
        return vn;
    }

    /**
     * Whether all {@code p+1} actual arguments at the call are provably
     * <em>non-cyclic</em> (in the cyclicity analysis's NC set). This is the
     * soundness condition for replacing {@code m_callee} with the callee's
     * path-length summary: a summary bounds the result length by a finite
     * function of the input lengths, which is valid only when those inputs have
     * finite path length (acyclic). On a cyclic actual the bound is false (the
     * input's path length is unbounded), and a caller loop traversing the result
     * would be spuriously ranked — the unsoundness the corpus measurement caught.
     * When any actual is cyclic or unknown we fall back to CLP delegation, whose
     * {@code m_callee} call keeps the cyclic case correctly UNKNOWN.
     */
    private static boolean actualsAcyclic(BytecodeCyclicityAnalysis.Result cyclicity,
            BasicBlock block, int callIdx, int argc) {
        if (cyclicity == null) return false;
        NC nc = cyclicity.before(block, callIdx);
        List<String> stk = cyclicity.stackBefore(block, callIdx);
        if (nc == null || stk == null || stk.size() < argc) return false;
        for (int k = 0; k < argc; k++) {
            String name = stk.get(stk.size() - 1 - k);   // the top argc stack entries
            if (name == null || !nc.contains(name)) return false;
        }
        return true;
    }

    /** True iff {@code callIdx} is the only call instruction in {@code instrs}. */
    private static boolean isOnlyCall(List<BytecodeInstruction> instrs, int callIdx) {
        for (int i = 0; i < instrs.size(); i++) {
            if (i != callIdx && instrs.get(i) instanceof CallInstruction) return false;
        }
        return true;
    }

    /**
     * A summary is usable for {@code extend^PL} iff it is a genuine bounded
     * input→output relation of the right arity ({@code p+1} callee inputs, output
     * stack {@code 1} for a value-returning callee else {@code 0}). ⊤ would give
     * an unconstrained result — strictly weaker than CLP delegation (which calls
     * the callee's own precise predicate) — so we fall back in that case.
     */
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
    private static final class EmitCtx {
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
         *  #constantIntLocals} / {@link #denot}). */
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
                    && isGuardLed(b) && !hasCall(b);
        }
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

    private static boolean hasCall(BasicBlock b) {
        for (BytecodeInstruction in : b.getInstructions()) {
            if (in instanceof CallInstruction) return true;
        }
        return false;
    }

    /**
     * Detects locals that hold a <em>method-global integer constant</em>: written
     * exactly once, by an integer {@code const}-then-{@code store} in the entry
     * block, and never otherwise reassigned (no other {@code store}, no
     * {@code iinc}). Such a local equals its constant at every program point after
     * the entry.
     *
     * <p>Used to constant-fold {@code iload <const-local>} into {@code iconst c}
     * (see {@link #denot}): the constant flows into the arithmetic and the stack
     * operand is projected out by {@code seqCompose}, baking the constant into the
     * relation coefficient (e.g. {@code lo3 = li3 - 1}, like {@code iinc}'s
     * {@code -1}) WITHOUT leaving a rigid constant <em>argument</em>. The latter is
     * essential for soundness: pinning the constant as a head-argument equality
     * would present the rigid argument as a trivially-bounded measure, admitting a
     * spurious ranking of even diverging integer loops (see {@code main_count_sub_neg}).
     * Folding leaves the step argument unconstrained, so cTI finds the real counter
     * measure when the loop decreases and nothing when it diverges.
     *
     * @return local index → constant value (only definitely-constant locals)
     */
    private static Map<Integer, Integer> constantIntLocals(CFG cfg, BasicBlock entry) {
        Map<Integer, Integer> value = new LinkedHashMap<Integer, Integer>();
        Map<Integer, Integer> defs = new LinkedHashMap<Integer, Integer>();
        for (BasicBlock b : cfg.getBlocks()) {
            List<BytecodeInstruction> in = b.getInstructions();
            for (int i = 0; i < in.size(); i++) {
                BytecodeInstruction ins = in.get(i);
                if (ins instanceof StoreInstruction) {
                    int k = ((StoreInstruction) ins).getIndex();
                    defs.put(k, defs.containsKey(k) ? defs.get(k) + 1 : 1);
                    if (b == entry && i > 0 && in.get(i - 1) instanceof ConstInstruction
                            && !((ConstInstruction) in.get(i - 1)).isNull()
                            && !((ConstInstruction) in.get(i - 1)).isFree()) {
                        value.put(k, ((ConstInstruction) in.get(i - 1)).getIntValue());
                    }
                } else if (ins instanceof IncInstruction) {
                    int k = ((IncInstruction) ins).getIndex();
                    defs.put(k, defs.containsKey(k) ? defs.get(k) + 1 : 1);
                }
            }
        }
        Map<Integer, Integer> result = new LinkedHashMap<Integer, Integer>();
        for (Map.Entry<Integer, Integer> e : value.entrySet()) {
            if (defs.get(e.getKey()) != null && defs.get(e.getKey()).intValue() == 1) {
                result.put(e.getKey(), e.getValue());
            }
        }
        return result;
    }

    /**
     * True iff the instruction right after {@code idx} in {@code block} is an
     * integer {@code add}/{@code sub} — i.e. the value just loaded is consumed as
     * an arithmetic operand. Used to fold a constant local only when it feeds
     * arithmetic (the loop step), never when it is a comparison bound.
     */
    private static boolean feedsArithmetic(BasicBlock block, int idx) {
        List<BytecodeInstruction> in = block.getInstructions();
        if (idx + 1 >= in.size()) return false;
        BytecodeInstruction next = in.get(idx + 1);
        return next instanceof AddInstruction || next instanceof SubInstruction;
    }

    /**
     * The constant value of the TOP operand of an arithmetic instruction at
     * {@code idx} — i.e. the value pushed by the immediately preceding instruction
     * — when that operand is a compile-time integer constant (an {@code iconst} or
     * a method-global constant local), else {@code null}. Used by {@code mul}/
     * {@code div} to recover a linear relation: {@code i * c}, {@code i / c} are
     * linear when {@code c} is constant, non-linear otherwise. For {@code div} the
     * top operand is the divisor (Java pushes {@code i} then {@code c} for
     * {@code i / c}), so this is exactly the constant we need.
     */
    /** {@code 2^k} for a constant shift amount {@code k} in {@code [0,30]}, else
     *  {@code null} (non-constant or out-of-range shift → non-linear, left free). */
    private static Integer pow2(Integer k) {
        if (k == null || k.intValue() < 0 || k.intValue() > 30) return null;
        return Integer.valueOf(1 << k.intValue());
    }

    private static Integer topConstOperand(BasicBlock block, int idx,
            Map<Integer, Integer> constLocals) {
        if (idx == 0) return null;
        BytecodeInstruction prev = block.getInstructions().get(idx - 1);
        if (prev instanceof ConstInstruction) {
            ConstInstruction c = (ConstInstruction) prev;
            return (c.isNull() || c.isFree()) ? null : Integer.valueOf(c.getIntValue());
        }
        if (prev instanceof LoadInstruction) {
            int k = ((LoadInstruction) prev).getIndex();
            if (constLocals != null && constLocals.containsKey(k)) return constLocals.get(k);
            // Block-local reaching constant: a method-global constant misses the loop
            // body's own `y = 2` (it is not a single-def entry-block constant), yet the
            // divisor IS a compile-time constant at this site if the last write to slot
            // k earlier in THIS straight-line block is `iconst c; istore k` with no
            // intervening redefinition. Recovering it turns `x / y` (y=2 in-loop) into a
            // constant-divisor div the envelope can rank.
            return blockLocalConstStore(block, idx - 1, k);
        }
        return null;
    }

    /**
     * The compile-time value of slot {@code k} at instruction {@code at} when the
     * nearest preceding definition of {@code k} in the same block is a constant store
     * ({@code iconst c; istore k}), else {@code null}. Scans straight-line backward;
     * stops at the first definition of {@code k} (a non-constant store or an iinc
     * means the value is not a known constant here).
     */
    private static Integer blockLocalConstStore(BasicBlock block, int at, int k) {
        List<BytecodeInstruction> in = block.getInstructions();
        for (int i = at - 1; i >= 0; i--) {
            BytecodeInstruction ins = in.get(i);
            if (ins instanceof IncInstruction && ((IncInstruction) ins).getIndex() == k) {
                return null;                       // k mutated by iinc — not constant
            }
            if (ins instanceof StoreInstruction && ((StoreInstruction) ins).getIndex() == k) {
                if (i > 0 && in.get(i - 1) instanceof ConstInstruction) {
                    ConstInstruction c = (ConstInstruction) in.get(i - 1);
                    return (c.isNull() || c.isFree()) ? null : Integer.valueOf(c.getIntValue());
                }
                return null;                       // last def of k is not a constant
            }
        }
        return null;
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

    /**
     * Emits the clauses for a block whose input→output relation is the one
     * polyhedron {@code c} (the no-call and opt-in extend^PL cases): a fact binding
     * {@code RET} at an exit block, or one {@code b(v̌) :- c, succ(v̂)} clause per
     * successor, inlining inlinable successors (see above).
     */
    private static void emitRelationClauses(List<ClpPlClause> result, String functor,
            List<String> head, PLPolyhedron c, Set<BasicBlock> succs, EmitCtx ctx) {
        if (succs.isEmpty()) {
            int mOut = c.getSo();
            PolyToClp.Emitted em = PolyToClp.emit(c, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
            List<String> cons = new ArrayList<String>(em.constraints);
            if (ctx.methodNonVoid && mOut >= 1) cons.add(RET + " = " + em.repr(ItsVars.OUT_STK + (mOut - 1)));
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
            PLPolyhedron full = compose(target, ctx.n, tMIn,
                    0, target.getInstructions().size(),
                    ctx.cyclicity, ctx.sharing, ctx.aliasing, ctx.typing, ctx.constLocals);
            Set<BasicBlock> tsuccs = ctx.cfg.successorsOf(target);
            // Disequality split of the inlined guard block (single-predecessor int !=):
            // split target's relation on its compared operand BEFORE composing it into
            // this edge, so each convex sign-region propagates independently — uniform
            // with the ITS path. Each half is an alternative inline continuation, so it
            // gets its own copy of the inline chain. Non-guard targets yield [full].
            for (PLPolyhedron fh : disequalitySplit(full, target, target.getInstructions(), tMIn, ctx.typing)) {
                PLPolyhedron merged = c.seqCompose(fh);
                if (tsuccs.isEmpty()) {
                    int mOut = merged.getSo();
                    PolyToClp.Emitted em = PolyToClp.emit(merged, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
                    List<String> cons = new ArrayList<String>(em.constraints);
                    if (ctx.methodNonVoid && mOut >= 1) cons.add(RET + " = " + em.repr(ItsVars.OUT_STK + (mOut - 1)));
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
                    + "(" + join(withRet(succArgs(em, ctx.n, mOut), ctx.methodNonVoid)) + ")";
            result.add(new ClpPlClause(functor, head,
                    new ArrayList<String>(em.constraints), one(body)));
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
        if (DIVERGE_FUNCTOR.equals(target.firstBlockFunctor)) {
            result.add(new ClpPlClause(functor, head, new ArrayList<String>(emPre.constraints),
                    one(DIVERGE_FUNCTOR)));
            return;
        }
        List<String> divArgs = calleeNonVoid
                ? appended(calleeArgs, "T" + (fresh[0]++)) : calleeArgs;
        result.add(new ClpPlClause(functor, head, new ArrayList<String>(emPre.constraints),
                one(target.firstBlockFunctor != null
                        ? prefixFunctor(target) + "(" + join(divArgs) + ")"
                        : "true")));
    }

    /**
     * Composes the post-call tail. The post-call input frame's variable types
     * are not tracked precisely (delegation), so the entry identity carries no
     * non-negativity here; the per-instruction denotations still apply.
     *
     * <p><b>Value-length unknown across the call, inside a loop.</b> A
     * {@code putfield} in the post-call tail stores a value whose path length is
     * a post-call survivor (e.g. a freshly-constructed node whose {@code <init>}
     * we modelled by CLP delegation, not by a Def 51 callee summary). Its path
     * length is therefore <em>unknown</em> here, so the Def 37 growth bound
     * {@code li_i + si_value ≥ lo_i} references a free variable. In straight-line
     * code that is fine (the caller pins {@code si_value} to a constant and the
     * bound stays useful), but when the call block lies on a CFG cycle the
     * {@code _ft} predicate is recursive and the free {@code si_value} would let
     * the affine level mapping read the unbounded term-condition as "terminates".
     * We therefore pass
     * {@code valueKnown = !blockInLoop}: only inside a loop is the growth bound
     * dropped. Dropping an upper bound only <em>enlarges</em> the polyhedron, so
     * this is a sound over-approximation; the precise bound returns once the
     * Def 51 callee summary threads the value's length through the call.
     */
    private static PLPolyhedron composeTail(BasicBlock block, int n, int mPost,
            int from, int to, boolean blockInLoop,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals) {
        PLPolyhedron c = identity(n, mPost, null, null);
        int m = mPost;
        for (int i = from; i < to; i++) {
            PLPolyhedron d = denot(block, instrAt(block, i), i, n, m, !blockInLoop,
                    cyclicity, sharing, typing, constLocals);
            PLPolyhedron prev = c;
            c = c.seqCompose(d);
            prev.dispose();   // owned, dead after seqCompose copies it
            d.dispose();
            m = d.getSo();
        }
        return c;
    }

    /** Identity denotation over (n, m), injecting Def 36 ≥0 for reference inputs. */
    private static PLPolyhedron identity(int n, int m, TypeFrame tf, AliasingState al) {
        boolean[] refL = refLocals(tf, n);
        boolean[] refS = refStack(tf, m);
        return Unchanged.of(n, m, m, java.util.Collections.<Integer>emptySet(),
                java.util.Collections.<Integer>emptySet(), refL, refS, al);
    }

    // =========================================================================
    // Per-instruction denotation dispatch (Def 37)
    // =========================================================================

    static PLPolyhedron denot(BasicBlock block, BytecodeInstruction instr,
            int idx, int n, int m, boolean valueKnown,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals) {
        return denot(block, instr, idx, n, m, valueKnown, cyclicity, sharing, typing,
                constLocals, false, java.util.Collections.<BytecodeInstruction, Integer>emptyMap());
    }

    /**
     * As {@link #denot}, with {@code divFloorPos} selecting the FLOOR division
     * envelope for a constant-divisor {@code idiv} (sound only under a dividend ≥ 0
     * guard — see the constant-divisor sign-split at the block-emission site), and
     * {@code fieldGhosts} mapping the get/putfield instructions promoted to ghost
     * locals (the field-counter abstraction, {@link FieldGhostPromotion}) to their
     * ghost slot. The default (no-flag) overload uses the truncation envelope and
     * promotes no field.
     */
    static PLPolyhedron denot(BasicBlock block, BytecodeInstruction instr,
            int idx, int n, int m, boolean valueKnown,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals, boolean divFloorPos,
            Map<BytecodeInstruction, Integer> fieldGhosts) {

        if (instr instanceof LoadInstruction) {
            int k = ((LoadInstruction) instr).getIndex();
            // Solution A — constant-fold a load of a method-global constant local
            // when it feeds ARITHMETIC: treat `iload <const-local>` as `iconst c`.
            // The constant flows into the following add/sub and the stack operand is
            // projected out by seqCompose, baking the constant into the relation
            // coefficient (lo = li - c, like iinc) WITHOUT leaving a rigid constant
            // argument that would read as a bounded measure (see
            // constantIntLocals).
            //
            // Restricted to an arithmetic-operand use (next instr is add/sub). A
            // constant used as a COMPARISON bound (e.g. the `n` of `i < n`) must NOT
            // be folded: cTI ranks an up-counter via the two-variable measure
            // `n - i`, and folding `n` to a literal removes the bound variable it
            // needs, turning a terminating loop UNKNOWN. Folding is value-correct
            // regardless; this guard is purely to preserve precision.
            if (constLocals != null && constLocals.containsKey(k)
                    && feedsArithmetic(block, idx)) {
                return PathLengthDenotation.denotConst(n, m, constLocals.get(k).intValue(),
                        false, null, null, null);
            }
            return PathLengthDenotation.denotLoad(n, m, k, null);
        }
        if (instr instanceof StoreInstruction) {
            return PathLengthDenotation.denotStore(n, m, ((StoreInstruction) instr).getIndex(), null);
        }
        if (instr instanceof ConstInstruction) {
            ConstInstruction c = (ConstInstruction) instr;
            // A free constant (float/double literal) pushes an unknown value.
            if (c.isFree()) return PathLengthDenotation.denotFreshValue(n, m, null);
            return PathLengthDenotation.denotConst(n, m, c.isNull() ? 0 : c.getIntValue(),
                    c.isNull(), null, null, null);
        }
        if (instr instanceof NewInstruction) {
            return PathLengthDenotation.denotNew(n, m, null, null, null);
        }
        if (instr instanceof DupInstruction) {
            return PathLengthDenotation.denotDup(n, m, null);
        }
        if (instr instanceof NegInstruction) {
            return PathLengthDenotation.denotNeg(n, m, null);
        }
        if (instr instanceof OpaqueUnaryInstruction) {
            // Opaque numeric conversion (fp crossing / narrowing int): result free.
            return PathLengthDenotation.denotOpaqueUnary(n, m, null);
        }
        if (instr instanceof StackShuffleInstruction) {
            int[] src = StackShuffleInstruction.outputSources(
                    ((StackShuffleInstruction) instr).getKind(), m);
            return PathLengthDenotation.denotShuffle(n, m, src, null);
        }
        if (instr instanceof CatchInstruction) {
            // Handler entry: discard the operand stack, push one fresh exception
            // reference (TOPLAS 2010 §5). Output stack depth is 1 regardless of m.
            return PathLengthDenotation.denotCatch(n, m, null);
        }
        if (instr instanceof PopInstruction) {
            return PathLengthDenotation.denotPop(n, m, ((PopInstruction) instr).getCount(), null);
        }
        if (instr instanceof AddInstruction) {
            return PathLengthDenotation.denotAdd(n, m, null);
        }
        if (instr instanceof SubInstruction) {
            return PathLengthDenotation.denotSub(n, m, null);
        }
        if (instr instanceof MulInstruction) {
            // Exact only when the top operand is a known constant c (then
            // so = c * si_{m-2}); otherwise the product is non-linear and the
            // result is left free (sound over-approximation).
            return PathLengthDenotation.denotMul(n, m, topConstOperand(block, idx, constLocals));
        }
        if (instr instanceof DivInstruction) {
            // idiv truncates toward zero: the floor bound is unsound for negative
            // dividends, so by default we pass floorDivision=false and emit the
            // sign-agnostic truncation envelope si-(c-1) <= c*so <= si+(c-1) (sound,
            // both signs). The constant-divisor sign-split asks for the tighter FLOOR
            // envelope (divFloorPos), valid because that region is guarded dividend ≥ 0.
            return PathLengthDenotation.denotDiv(n, m, topConstOperand(block, idx, constLocals), divFloorPos);
        }
        if (instr instanceof ShlInstruction) {
            // i << k = i * 2^k: multiplication by a power of two (constant shift).
            return PathLengthDenotation.denotMul(n, m, pow2(topConstOperand(block, idx, constLocals)));
        }
        if (instr instanceof ShrInstruction) {
            // i >> k = floor(i / 2^k) (arithmetic shift rounds toward -inf for ALL
            // signs): the floor bound is sound here, so pass floorDivision=true —
            // exposes the geometric decrease of while (i>0) i>>=1.
            return PathLengthDenotation.denotDiv(n, m, pow2(topConstOperand(block, idx, constLocals)), true);
        }
        if (instr instanceof OpaqueIntOpInstruction) {
            // rem / ushr / and / or / xor: result left free (denotMul with no
            // constant operand is the free pop-two/push-one relation).
            return PathLengthDenotation.denotMul(n, m, null);
        }
        if (instr instanceof IncInstruction) {
            IncInstruction inc = (IncInstruction) instr;
            return PathLengthDenotation.denotInc(n, m, inc.getIndex(), inc.getIncrement(), null);
        }
        if (instr instanceof GetFieldInstruction) {
            // Integer field promoted to a ghost local (field counter): pop the
            // receiver, push the ghost's tracked value instead of a free integer.
            Integer ghost = fieldGhosts.get(instr);
            if (ghost != null) {
                return PathLengthDenotation.denotGetfieldToGhost(n, m, ghost.intValue());
            }
            GetFieldInstruction gf = (GetFieldInstruction) instr;
            NC nc = cyclicity != null ? cyclicity.before(block, idx) : null;
            // Identify the receiver by the cyclicity analysis's OWN stack naming
            // (l/s/t value names), not by stack position — the two do not align.
            String receiver = cyclicity != null ? top(cyclicity.stackBefore(block, idx)) : null;
            // NC.contains(v) == "v is non-cyclic". Receiver might be cyclic iff
            // cyclicity is unknown OR the receiver is NOT in the non-cyclic set.
            boolean recCyclic = nc == null || receiver == null || !nc.contains(receiver);
            return PathLengthDenotation.denotGetfield(n, m, gf.isPrimitiveField(), recCyclic,
                    null, null, null);
        }
        if (instr instanceof PutFieldInstruction) {
            // Promoted integer field: store the popped value into the ghost local.
            Integer ghost = fieldGhosts.get(instr);
            if (ghost != null) {
                return PathLengthDenotation.denotPutfieldFromGhost(n, m, ghost.intValue());
            }
            return putfield(block, idx, n, m, valueKnown, cyclicity, sharing, typing);
        }
        if (instr instanceof IfEqOfTypeInstruction) {
            return PathLengthDenotation.denotIfeq(n, m, null, null, null);
        }
        if (instr instanceof IfNeOfTypeInstruction) {
            TypeFrame tf = typing != null ? typing.before(block, idx) : null;
            boolean topRef = tf != null && tf.stack(m - 1) == Ty.REF;
            ConditionalOperand op = ((IfNeOfTypeInstruction) instr).getOperand();
            // The else edge of a compare-to-zero (i ≤ 0): inject si ≤ 0 (the negated
            // guard). Always an int operand, so the bound is sound; skip if the slot
            // is somehow a reference (length ≥ 0 makes ≤ 0 pin it to 0 — avoid).
            if (op == ConditionalOperand.INT_NONPOSITIVE && !topRef) {
                return PathLengthDenotation.denotIfTopNonPositive(n, m, null, null, null);
            }
            // A non-null reference (length ≥ 1) OR a strictly-positive int guard
            // (i > 0 on this edge) gives si_{m-1} ≥ 1 — the latter ranks a
            // down-counter loop.
            boolean topGeOne = topRef || op == ConditionalOperand.INT_POSITIVE;
            return PathLengthDenotation.denotIfne(n, m, topGeOne, null, null, null);
        }
        if (instr instanceof IfCmpInstruction) {
            // pops two operands; injects the relation that holds on this edge so an
            // up-counter (i < n) ranks on n − i.
            return PathLengthDenotation.denotIfcmp(n, m, mapCmpOp(((IfCmpInstruction) instr).getOp()));
        }
        if (instr instanceof ArrayLengthInstruction) {
            return PathLengthDenotation.denotArrayLength(n, m, null, null, null);
        }
        if (instr instanceof NewArrayInstruction) {
            return PathLengthDenotation.denotNewArray(n, m,
                    ((NewArrayInstruction) instr).getDimensions(), null, null, null);
        }
        if (instr instanceof ArrayLoadInstruction) {
            return PathLengthDenotation.denotArrayLoad(n, m,
                    ((ArrayLoadInstruction) instr).isReferenceElement(), null, null, null);
        }
        if (instr instanceof ArrayStoreInstruction) {
            return PathLengthDenotation.denotArrayStore(n, m, null, null, null);
        }
        if (instr instanceof GetStaticInstruction) {
            return PathLengthDenotation.denotGetStatic(n, m,
                    ((GetStaticInstruction) instr).isPrimitive(), null, null, null);
        }
        if (instr instanceof PutStaticInstruction) {
            return PathLengthDenotation.denotPutStatic(n, m, null, null, null);
        }
        if (instr instanceof CallInstruction) {
            // A recognised trivial accessor call promoted to the field-counter ghost
            // (AccessorFieldGhostPromotion) — present in fieldGhosts. A mapped slot
            // (≥ 0): a getter reads the ghost (pop receiver, push value — same arity
            // as getfield-to-ghost), a setter writes it (pop receiver and value — same
            // arity as putfield-from-ghost). A non-mapped accessor (slot −1, e.g. the
            // accumulator a.getF()) keeps the right stack arity with a free result.
            // Reached only for accessor-call blocks routed through the call-free
            // composition (addMethodToIts's effective-call test). Any OTHER call is not
            // in the map and falls through to the legacy identity (unchanged behaviour).
            Integer ghost = fieldGhosts.get(instr);
            if (ghost != null) {
                CallInstruction call = (CallInstruction) instr;
                boolean nonVoid = !"void".equals(call.getReturnType());
                if (ghost.intValue() >= 0) {
                    return nonVoid
                            ? PathLengthDenotation.denotGetfieldToGhost(n, m, ghost.intValue())
                            : PathLengthDenotation.denotPutfieldFromGhost(n, m, ghost.intValue());
                }
                int popped = call.getActualCount();
                PLPolyhedron popRel = PathLengthDenotation.denotPop(n, m, popped, null);
                return nonVoid
                        ? popRel.seqCompose(PathLengthDenotation.denotFreshValue(n, m - popped, null))
                        : popRel;
            }
        }
        // Unknown instruction: identity (sound).
        return identity(n, m, null, null);
    }

    /** Maps a bytecode {@code if_icmp} operator to the path-length denotation's. */
    private static PathLengthDenotation.IfCmpOp mapCmpOp(IfCmpInstruction.Op op) {
        switch (op) {
            case EQ: return PathLengthDenotation.IfCmpOp.EQ;
            case NE: return PathLengthDenotation.IfCmpOp.NE;
            case LT: return PathLengthDenotation.IfCmpOp.LT;
            case LE: return PathLengthDenotation.IfCmpOp.LE;
            case GT: return PathLengthDenotation.IfCmpOp.GT;
            case GE: return PathLengthDenotation.IfCmpOp.GE;
            default: return PathLengthDenotation.IfCmpOp.NE;
        }
    }

    private static PLPolyhedron putfield(BasicBlock block, int idx, int n, int m,
            boolean valueKnown, BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing, BytecodeTypeAnalysis.Result typing) {
        TypeFrame tf = typing != null ? typing.before(block, idx) : null;
        Ty valTy = tf != null ? tf.stack(m - 1) : Ty.UNKNOWN;
        Sh sh = sharing != null ? sharing.before(block, idx) : null;

        if (valTy == Ty.INT) {
            // integer field: no heap-shape change
            return PathLengthDenotation.denotPutfield(n, m, true, false, null, null, null, null, null);
        }
        // Identify the receiver/value (and the surviving stack slots) by the
        // analyses' OWN stack value names — stack position and value name do not
        // align (see denotGetfield), so positional "s_k" names would miss that
        // e.g. the receiver IS `this`, dropping the growth on `this`. The receiver
        // is second-from-top, the value the top.
        List<String> stk = cyclicity != null ? cyclicity.stackBefore(block, idx) : null;
        String receiver = stackName(stk, m, m - 2);
        String value = stackName(stk, m, m - 1);
        // When the stored value's path length is unknown (a post-call survivor,
        // see composeTail), the growth bound li_i + si_value ≥ lo_i references a
        // free unbounded variable that would admit a spurious affine ranking; suppress it by
        // taking the no-growth branch (sound: it only drops an upper bound).
        boolean recvShareVal = !valueKnown
                || (valTy == Ty.UNKNOWN)
                || (sh != null && BytecodeSharingAnalysis.shares(sh, receiver, value));
        Set<Integer> L = new LinkedHashSet<Integer>();
        for (int j = 0; j < n; j++) {
            if (sh != null && !BytecodeSharingAnalysis.shares(sh, "l" + j, receiver)) L.add(j);
        }
        Set<Integer> S = new LinkedHashSet<Integer>();
        for (int k = 0; k < m - 2; k++) {
            if (sh != null && !BytecodeSharingAnalysis.shares(sh, stackName(stk, m, k), receiver)) S.add(k);
        }
        return PathLengthDenotation.denotPutfield(n, m, false, recvShareVal, L, S, null, null, null);
    }

    /**
     * Value name of stack position {@code pos} (0 = bottom) from the analysis's
     * stack list, aligning the list's top with position {@code m-1}; falls back to
     * the positional name {@code "s"+pos} when unavailable.
     */
    private static String stackName(List<String> stk, int m, int pos) {
        if (stk != null) {
            int i = pos + (stk.size() - m);
            if (i >= 0 && i < stk.size()) return stk.get(i);
        }
        return "s" + pos;
    }

    // =========================================================================
    // Call-effect helpers (extend US/UL via sharing)
    // =========================================================================

    private static boolean localUnchanged(int j, Set<Integer> modParams, Sh sh,
            int argBase, int p) {
        if (sh == null) return false;  // unknown sharing → conservatively changed
        for (int k : modParams) {
            if (BytecodeSharingAnalysis.shares(sh, "l" + j, "s" + (argBase + k))) return false;
        }
        return true;
    }

    private static boolean stackUnchanged(int k, Set<Integer> modParams, Sh sh,
            int argBase, int p) {
        if (sh == null) return false;
        for (int mp : modParams) {
            if (BytecodeSharingAnalysis.shares(sh, "s" + k, "s" + (argBase + mp))) return false;
        }
        return true;
    }

    private static Set<Integer> modifiedParams(Program program, CallInstruction call, int p) {
        // A call changes a caller variable's path-length only through the HEAP — the
        // callee mutating (a structure reachable from) a REFERENCE argument. An int
        // argument is passed by value: the callee reassigning its own int local can
        // never be observed by the caller, so it must NOT havoc the caller's copy
        // (otherwise a down-counter loop calling a pure int helper — FactSum.factSum
        // calling fact(n) — loses its counter and is wrongly UNKNOWN).
        int argc = call.getActualCount();
        Set<Integer> modified = new LinkedHashSet<Integer>();
        Method callee = lookup(program, call);
        if (callee == null) {
            // Unknown callee: every REFERENCE argument may be mutated (int args never).
            for (int k = 0; k < argc; k++) if (isReferenceArg(call, k)) modified.add(k);
            return modified;
        }
        for (BasicBlock b : callee.getCfg().getBlocks()) {
            for (BytecodeInstruction in : b.getInstructions()) {
                if (in instanceof StoreInstruction) {
                    int i = ((StoreInstruction) in).getIndex();
                    if (i >= 0 && i < argc && isReferenceArg(call, i)) modified.add(i);
                }
            }
        }
        return modified;
    }

    /**
     * Whether actual argument {@code k} of {@code call} is a reference (so the
     * callee could mutate the caller's view of it through the heap). For a virtual
     * call argument 0 is the receiver (always a reference); the rest, and all
     * arguments of a static call, are typed from the call signature. Primitive
     * (int/long/…) arguments are pass-by-value and never affect the caller.
     */
    private static boolean isReferenceArg(CallInstruction call, int k) {
        if (!call.isStatic() && k == 0) return true;          // receiver
        int paramIdx = call.isStatic() ? k : k - 1;
        List<String> ptypes = signatureParamTypes(call.getSignature());
        if (paramIdx < 0 || paramIdx >= ptypes.size()) return true;   // unknown → conservative
        return !isPrimitiveTypeName(ptypes.get(paramIdx));
    }

    /**
     * Local slots that DEFINITELY hold an array reference for the whole method and
     * are never reassigned. An array's path-length is its length (TOPLAS 2010,
     * footnote 2) — which is immutable: no call can change an existing array's
     * length, whatever the callee mutates through a shared element. So such a local
     * <em>survives</em> every call (Def 44 US/UL), even where the conservative
     * sharing-based survivor test ({@link #localUnchanged}) would havoc it because
     * it may-shares with a mutated reference argument. That is exactly what loses
     * {@code LinkedList.main}: its {@code args} shares its {@code String} elements
     * with the {@code Entry} objects pushed into the list by {@code addToStart}, so
     * the receiver-mutation havocs {@code args} and the {@code i < args.length}
     * bound stops being loop-invariant — yet {@code args.length} never moves.
     *
     * <p>Conservative subset: array-typed parameters (source-form descriptor ending
     * in {@code "[]"}) that are never the target of a {@code store}/{@code iinc}. A
     * never-reassigned array parameter holds that array (or {@code null}) throughout;
     * either way its path-length is call-invariant, so preserving it is sound.
     */
    private static Set<Integer> arrayBackedLocals(Method method) {
        List<String> ptypes = signatureParamTypes(method.getSignature());
        Set<Integer> arr = new LinkedHashSet<Integer>();
        int slot = method.isStatic() ? 0 : 1;     // slot 0 is `this` for instance methods
        for (String t : ptypes) {
            if (t.endsWith("[]")) arr.add(slot);
            slot += 1;                             // the pipeline models every value as one slot
        }
        if (arr.isEmpty()) return arr;
        for (BasicBlock b : method.getCfg().getBlocks()) {
            for (BytecodeInstruction in : b.getInstructions()) {
                if (in instanceof StoreInstruction) arr.remove(((StoreInstruction) in).getIndex());
                else if (in instanceof IncInstruction) arr.remove(((IncInstruction) in).getIndex());
            }
        }
        return arr;
    }

    private static List<String> signatureParamTypes(String signature) {
        List<String> out = new ArrayList<String>();
        if (signature == null) return out;
        int open = signature.indexOf('('), close = signature.indexOf(')');
        if (open < 0 || close <= open + 1) return out;
        for (String t : signature.substring(open + 1, close).split(",")) {
            String s = t.trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    private static boolean isPrimitiveTypeName(String t) {
        switch (t) {
            case "int": case "long": case "float": case "double":
            case "boolean": case "byte": case "char": case "short": return true;
            default: return false;
        }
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

    private static int calleeMaxLocals(Program program, CallInstruction call) {
        Method callee = lookup(program, call);
        if (callee == null) return call.getActualCount();
        return maxLocals(callee, initLocalsGuess(callee, call.getActualCount()));
    }

    private static int initLocalsGuess(Method callee, int virtualGuess) {
        // Callee arity = receiver?+params. We approximate via the call's p+1 unless
        // the callee clearly grows locals; maxLocals() then lifts to the real count.
        return virtualGuess;
    }

    private static Method lookup(Program program, CallInstruction call) {
        if (program == null) return null;
        return program.resolve(call.getImplementationClasses(),
                call.getMethodName(), call.getSignature());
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

    /** Top (last) element of the analysis's value-named stack, or null if empty. */
    private static String top(List<String> stack) {
        return (stack == null || stack.isEmpty()) ? null : stack.get(stack.size() - 1);
    }

    private static boolean[] refLocals(TypeFrame tf, int n) {
        boolean[] r = new boolean[n];
        if (tf == null) return r;
        for (int j = 0; j < n; j++) r[j] = tf.local(j) == Ty.REF;
        return r;
    }

    private static boolean[] refStack(TypeFrame tf, int m) {
        boolean[] r = new boolean[m];
        if (tf == null) return r;
        for (int k = 0; k < m; k++) r[k] = tf.stack(k) == Ty.REF;
        return r;
    }

    // =========================================================================
    // Naming
    // =========================================================================

    private static String methodFunctor(String mName, ClpPlContext context) {
        return "m_" + mName + context.suffix();
    }

    private static String prefixFunctor(CallTarget target) {
        return target.firstBlockFunctor;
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

    /**
     * Adds the {@link #DIVERGE_FUNCTOR} location and its unconditional self-loop to
     * {@code its} (idempotent guard on the location set). Any predecessor edge into
     * it is therefore a non-terminating path.
     */
    public static void addDivergentSink(IntegerTransitionSystem its, int frameLocals, int frameStack) {
        // Guard on the self-LOOP, not the location: a divergent edge into the sink
        // already registers the location (addTransition records endpoints), so a
        // location-presence check would skip adding the loop that makes it diverge.
        for (ItsTransition t : its.transitions()) {
            if (DIVERGE_FUNCTOR.equals(t.source().name())) return;
        }
        ItsLocation sink = new ItsLocation(DIVERGE_FUNCTOR, headArgs(frameLocals, frameStack));
        its.addLocation(sink);
        its.addTransition(new ItsTransition(sink, sink,
                Collections.<ItsLinearConstraint>emptyList(),
                exprs(outArgs(frameLocals, frameStack))));
    }

    private static List<String> headArgs(int n, int m) {
        List<String> a = names(ItsVars.IN_LOC, n);
        a.addAll(names(ItsVars.IN_STK, m));
        return a;
    }

    private static List<String> outArgs(int n, int m) {
        List<String> a = names(ItsVars.OUT_LOC, n);
        a.addAll(names(ItsVars.OUT_STK, m));
        return a;
    }

    private static List<String> names(String prefix, int count) {
        List<String> a = new ArrayList<String>();
        for (int i = 0; i < count; i++) a.add(prefix + i);
        return a;
    }

    private static List<String> one(String s) {
        List<String> l = new ArrayList<String>();
        l.add(s);
        return l;
    }

    private static String join(List<String> args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(args.get(i));
        }
        return sb.toString();
    }
}
