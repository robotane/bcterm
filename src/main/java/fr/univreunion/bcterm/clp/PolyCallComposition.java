package fr.univreunion.bcterm.clp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.BytecodeAliasingAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityEffects;
import fr.univreunion.bcterm.analysis.cyclicity.NC;
import fr.univreunion.bcterm.analysis.pathlength.ExtendPL;
import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.sharing.Sh;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTarget;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTargetResolver;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * The Def 44/50/51 call-composition machinery of the polyhedral builder: baking
 * a callee's body summary into the caller's block relation via {@code extend^PL},
 * the post-call continuation relation both export paths share, and the
 * call-effect helpers (survivor / definite-alias / heap-mutation sets) that feed
 * it. Split out of {@link PolyClpRelationBuilder} (pure code motion).
 */
final class PolyCallComposition {

    private PolyCallComposition() {}

    /**
     * The post-call continuation relation of a single-call ("composed") block:
     * {@code compose(prefix) ; extend^PL(call) ; composeTail(post-call)}. This is
     * exactly the polyhedron {@code buildBlock} emits as the Def 53 clause-(5)
     * composed-call CLP clause — the faithful model that carries a post-call
     * getfield decrease (e.g. {@code cursor = cursor.next} in {@code Sharing.expand},
     * giving {@code LI2 - LO2 - 1 >= 0}).
     *
     * <p>Factored out so {@code addMethodToIts} reuses the IDENTICAL composition
     * — same precise share sets ({@link ReturnSummaries#modifiedParams}), value-
     * numbering aliases ({@link #callSiteVn}) and callee summary — instead of an
     * ad-hoc reimplementation that would drop the decrease (a disjoint actual must
     * keep its caller's cursor decrease while a sharing one is havoced; getting
     * {@code modParams}/aliases wrong loses that). The ITS continuation edge then
     * extracts its guard from this relation, surfacing the strict decrease the
     * ranker needs. Returns {@code null} on a malformed frame (caller falls back).
     */
    static PLPolyhedron composedCallContinuation(Program program, Method method,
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
        PLPolyhedron cPre = PolyDenotations.compose(block, n, mIn, 0, callIdx,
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

    // =========================================================================
    // Def 50/51 call composition (extend^PL) — groundwork for baking callee
    // summaries into the block polyhedron instead of CLP delegation.
    // =========================================================================

    /**
     * Bakes a callee's body summary into the caller's running block relation via
     * {@code extend^PL} (Def 44) — the Def 50/51 alternative to the CLP delegation
     * (clause 5 {@code m_callee} + the {@code _ft} split).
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
    static PLPolyhedron composeCall(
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
    static Set<Integer> allBelow(int bound) {
        Set<Integer> s = new LinkedHashSet<Integer>();
        for (int i = 0; i < bound; i++) s.add(Integer.valueOf(i));
        return s;
    }

    /** Value-numbering frame just before {@code callIdx}, from a raw entry-Vn map. */
    static ReturnSummaries.Vn callSiteVn(Map<BasicBlock, ReturnSummaries.Vn> entryVn,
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
    static boolean actualsAcyclic(BytecodeCyclicityAnalysis.Result cyclicity,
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
    static boolean isOnlyCall(List<BytecodeInstruction> instrs, int callIdx) {
        for (int i = 0; i < instrs.size(); i++) {
            if (i != callIdx && instrs.get(i) instanceof CallInstruction) return false;
        }
        return true;
    }

    /**
     * Whether {@code b} contains a call that is NOT a promoted trivial accessor (a key
     * in {@code fieldGhosts}). A block whose every call is an accessor-ghost call has
     * no effective call: it routes through the call-free composition, where {@code
     * denot} turns each getter/setter into the field-counter ghost read/write
     * ({@link AccessorFieldGhostPromotion}). With no accessor promotion the map holds
     * no call keys, so this is exactly "contains a call".
     */
    static boolean hasEffectiveCall(BasicBlock b,
            Map<BytecodeInstruction, Integer> fieldGhosts) {
        for (BytecodeInstruction in : b.getInstructions()) {
            if (in instanceof CallInstruction && !fieldGhosts.containsKey(in)) return true;
        }
        return false;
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
    static PLPolyhedron composeTail(BasicBlock block, int n, int mPost,
            int from, int to, boolean blockInLoop,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            BytecodeTypeAnalysis.Result typing,
            Map<Integer, Integer> constLocals) {
        PLPolyhedron c = PolyDenotations.identity(n, mPost, null, null);
        int m = mPost;
        for (int i = from; i < to; i++) {
            PLPolyhedron d = PolyDenotations.denot(block, PolyClpRelationBuilder.instrAt(block, i),
                    i, n, m, !blockInLoop, cyclicity, sharing, typing, constLocals);
            PLPolyhedron prev = c;
            c = c.seqCompose(d);
            prev.dispose();   // owned, dead after seqCompose copies it
            d.dispose();
            m = d.getSo();
        }
        return c;
    }

    // =========================================================================
    // Call-effect helpers (extend US/UL via sharing)
    // =========================================================================

    static boolean localUnchanged(int j, Set<Integer> modParams, Sh sh,
            int argBase, int p) {
        if (sh == null) return false;  // unknown sharing → conservatively changed
        for (int k : modParams) {
            if (BytecodeSharingAnalysis.shares(sh, "l" + j, "s" + (argBase + k))) return false;
        }
        return true;
    }

    static boolean stackUnchanged(int k, Set<Integer> modParams, Sh sh,
            int argBase, int p) {
        if (sh == null) return false;
        for (int mp : modParams) {
            if (BytecodeSharingAnalysis.shares(sh, "s" + k, "s" + (argBase + mp))) return false;
        }
        return true;
    }

    static Set<Integer> modifiedParams(Program program, CallInstruction call, int p) {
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
    // Callee frame lookup
    // =========================================================================

    static int calleeMaxLocals(Program program, CallInstruction call) {
        Method callee = lookup(program, call);
        if (callee == null) return call.getActualCount();
        return PolyClpRelationBuilder.maxLocals(callee, initLocalsGuess(callee, call.getActualCount()));
    }

    private static int initLocalsGuess(Method callee, int virtualGuess) {
        // Callee arity = receiver?+params. We approximate via the call's p+1 unless
        // the callee clearly grows locals; maxLocals() then lifts to the real count.
        return virtualGuess;
    }

    static Method lookup(Program program, CallInstruction call) {
        if (program == null) return null;
        return program.resolve(call.getImplementationClasses(),
                call.getMethodName(), call.getSignature());
    }
}
