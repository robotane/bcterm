package fr.univreunion.bcterm.clp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.AliasExpression;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.aliasing.BytecodeAliasingAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.NC;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.sharing.Sh;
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
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueUnaryInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.StackShuffleInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;

/**
 * Builds the family of CLP(PL) relations for one method.
 *
 * <p>Def 53 of Spoto-Mesnard-Payet TOPLAS 2010, p.43: six clause families,
 * one predicate per block.  For each block the head variables are the
 * generic path-length names {@code L0..L{n-1}, S0..S{m-1}} corresponding
 * to the locals and stack depth at block entry; temporaries introduced
 * during simulation use the prefix {@code T}.
 *
 * <p>Clause #6 (divergent call) is the critical addition absent from the
 * legacy system: it directly enters the callee's first-block predicate,
 * modelling a potentially non-terminating execution through the callee.
 *
 * <p><b>Not the live builder.</b> The analyser's CLP/ITS export is driven by the
 * polyhedral, paper-faithful {@link PolyClpRelationBuilder} (Apron path-length +
 * Def 53 {@code extend^PL} composition). This earlier symbolic encoding predates
 * it and is kept as a comparison/regression baseline (exercised by
 * {@code ClpPlRelationBuilderCallEffectsTest}). It still defines the shared
 * {@link CallTarget} / {@link CallTargetResolver} call-resolution types that
 * {@link PolyClpRelationBuilder} and {@link ClpPlExporter} reuse.
 */
public final class ClpPlRelationBuilder {

    private ClpPlRelationBuilder() {}

    public interface CallTargetResolver {
        CallTarget resolve(Method caller, CallInstruction call, List<String> callArgs,
                           NC ncBefore, Sh shBefore);

        /**
         * Every concrete dispatch target of {@code call} — Class Hierarchy Analysis for
         * a virtual call. Default: the single {@link #resolve} target. The exporter
         * overrides it to enumerate every concrete override reachable by runtime
         * dispatch, so a possibly-diverging implementation is not silently dropped
         * (soundness for polymorphism). A non-virtual or unresolved call yields one.
         */
        default List<CallTarget> resolveAll(Method caller, CallInstruction call,
                List<String> callArgs, NC ncBefore, Sh shBefore) {
            return java.util.Collections.singletonList(
                    resolve(caller, call, callArgs, ncBefore, shBefore));
        }
    }

    public static final class CallTarget {
        final String methodFunctor;
        final String firstBlockFunctor;
        /** The callee method's {@code functorBase()} (drop key), or {@code null} when external/unresolved. */
        final String functorBase;

        CallTarget(String methodFunctor, String firstBlockFunctor) {
            this(methodFunctor, firstBlockFunctor, null);
        }

        CallTarget(String methodFunctor, String firstBlockFunctor, String functorBase) {
            this.methodFunctor = methodFunctor;
            this.firstBlockFunctor = firstBlockFunctor;
            this.functorBase = functorBase;
        }
    }

    // =========================================================================
    // Public entry point
    // =========================================================================

    /**
     * Generates all CLP(PL) clauses for {@code method}.
     *
     * @param method     the method to process
     * @param initLocals number of initial locals (1 + paramCount for virtual;
     *                   paramCount for static)
     * @return ordered list of clauses (method-entry predicate + block predicates)
     */
    public static List<ClpPlClause> build(Method method, int initLocals) {
        BytecodeSharingAnalysis.Result sharing = BytecodeSharingAnalysis.analyze(method, initLocals);
        BytecodeAliasingAnalysis.Result aliasing =
                BytecodeAliasingAnalysis.analyze(method, initLocals);
        return build(method, initLocals,
                BytecodeCyclicityAnalysis.analyze(
                        method, initLocals, java.util.Collections.<Integer>emptySet(), sharing),
                sharing, aliasing);
    }

    public static List<ClpPlClause> build(Method method, int initLocals,
                                          BytecodeCyclicityAnalysis.Result cyclicity) {
        BytecodeSharingAnalysis.Result sharing = BytecodeSharingAnalysis.analyze(method, initLocals);
        return build(method, initLocals, cyclicity,
                sharing, BytecodeAliasingAnalysis.analyze(method, initLocals));
    }

    public static List<ClpPlClause> build(Method method, int initLocals,
                                          BytecodeCyclicityAnalysis.Result cyclicity,
                                          BytecodeSharingAnalysis.Result sharing) {
        return build(method, initLocals, cyclicity, sharing,
                BytecodeAliasingAnalysis.analyze(method, initLocals));
    }

    public static List<ClpPlClause> build(Method method, int initLocals,
                                          BytecodeCyclicityAnalysis.Result cyclicity,
                                          BytecodeSharingAnalysis.Result sharing,
                                          BytecodeAliasingAnalysis.Result aliasing) {
        return build(method, initLocals, cyclicity, sharing, aliasing, ClpPlContext.DEFAULT,
                new CallTargetResolver() {
                    @Override
                    public CallTarget resolve(Method caller, CallInstruction call,
                                              List<String> callArgs, NC ncBefore, Sh shBefore) {
                        String calleeName = sanitize(call.getMethodName());
                        return new CallTarget("m_" + calleeName,
                                resolveCalleeFirstBlock(calleeName, caller, call, ClpPlContext.DEFAULT));
                    }
                });
    }

    public static List<ClpPlClause> build(Method method, int initLocals,
                                          BytecodeCyclicityAnalysis.Result cyclicity,
                                          BytecodeSharingAnalysis.Result sharing,
                                          ClpPlContext context,
                                          CallTargetResolver callResolver) {
        return build(method, initLocals, cyclicity, sharing,
                BytecodeAliasingAnalysis.analyze(method, initLocals), context, callResolver);
    }

    public static List<ClpPlClause> build(Method method, int initLocals,
                                          BytecodeCyclicityAnalysis.Result cyclicity,
                                          BytecodeSharingAnalysis.Result sharing,
                                          BytecodeAliasingAnalysis.Result aliasing,
                                          ClpPlContext context,
                                          CallTargetResolver callResolver) {
        List<ClpPlClause> result = new ArrayList<>();
        String mName = sanitize(method.getName());
        CFG cfg = method.getCfg();
        List<BasicBlock> blocks = cfg.getBlocks();
        if (blocks.isEmpty()) return result;

        // BFS: compute (nLocals, mStack) at each block entry
        Map<BasicBlock, int[]> frameAt = new LinkedHashMap<>();
        BasicBlock entry = blocks.get(0);
        frameAt.put(entry, new int[]{initLocals, 0});

        Deque<BasicBlock> queue = new ArrayDeque<>();
        Map<BasicBlock, Boolean> visited = new HashMap<>();
        queue.add(entry);
        visited.put(entry, Boolean.TRUE);

        while (!queue.isEmpty()) {
            BasicBlock block = queue.poll();
            int[] frame = frameAt.get(block);
            int[] exitFrame = simulateBlockCounts(block.getInstructions(), frame[0], frame[1]);
            for (BasicBlock succ : cfg.successorsOf(block)) {
                if (!visited.containsKey(succ)) {
                    frameAt.put(succ, new int[]{exitFrame[0], exitFrame[1]});
                    visited.put(succ, Boolean.TRUE);
                    queue.add(succ);
                }
            }
        }

        // Method entry clause: m_<name>(L0..L{n-1}) :- b_<name>_<id>(L0..L{n-1}).
        List<String> mArgs = localsArgs(initLocals);
        String entryCallAtom = blockFunctor(mName, entry, context)
                + "(" + join(mArgs) + ")";
        result.add(new ClpPlClause(methodFunctor(mName, context), mArgs,
                                   new ArrayList<>(), list1(entryCallAtom)));

        // Per-block clauses
        for (BasicBlock block : blocks) {
            int[] frame = frameAt.get(block);
            if (frame == null) continue;
            buildBlockClauses(result, method, mName, block, cfg,
                              frame[0], frame[1], frameAt, cyclicity, sharing, aliasing,
                              context, callResolver);
        }

        return result;
    }

    // =========================================================================
    // Block clause generation
    // =========================================================================

    private static void buildBlockClauses(
            List<ClpPlClause> result,
            Method method, String mName,
            BasicBlock block, CFG cfg,
            int nLocals, int mStack,
            Map<BasicBlock, int[]> frameAt,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            ClpPlContext context,
            CallTargetResolver callResolver) {

        String functor = blockFunctor(mName, block, context);
        // Head uses generic fixed names: L0..L{n-1}, S0..S{m-1}
        List<String> headArgs = headArgsList(nLocals, mStack);

        List<BytecodeInstruction> instrs = block.getInstructions();

        // Simulation state: uses L/S names at start, T_k temps as instructions fire
        int[] fresh = {0};   // per-clause temp counter
        Sim sim = new Sim(nLocals, mStack, fresh);

        List<String> constraints = new ArrayList<>();
        // Non-negativity on entry vars
        for (int i = 0; i < nLocals; i++) constraints.add("L" + i + " >= 0");
        for (int i = 0; i < mStack; i++)  constraints.add("S" + i + " >= 0");

        // Find first call instruction in the block
        int callIdx = -1;
        for (int i = 0; i < instrs.size(); i++) {
            if (instrs.get(i) instanceof CallInstruction) { callIdx = i; break; }
        }

        if (callIdx >= 0) {
            // Simulate up to (but not including) the call
            for (int i = 0; i < callIdx; i++) {
                addAliasConstraints(aliasing.before(block, i), sim, constraints);
                apply(instrs.get(i), sim, constraints,
                        cyclicity.before(block, i), cyclicity.after(block, i),
                        sharing.fieldWriteAffected(block, i));
                addAliasConstraints(aliasing.after(block, i), sim, constraints);
            }
            addAliasConstraints(aliasing.before(block, callIdx), sim, constraints);
            CallInstruction call = (CallInstruction) instrs.get(callIdx);
            List<BytecodeInstruction> tail = instrs.subList(callIdx + 1, instrs.size());

            emitCallClauses(result, method, mName, block, cfg, functor, headArgs,
                            constraints, sim, call, tail, callIdx, frameAt, cyclicity, sharing,
                            aliasing,
                            context, callResolver);
        } else {
            for (int i = 0; i < instrs.size(); i++) {
                addAliasConstraints(aliasing.before(block, i), sim, constraints);
                apply(instrs.get(i), sim, constraints,
                        cyclicity.before(block, i), cyclicity.after(block, i),
                        sharing.fieldWriteAffected(block, i));
                addAliasConstraints(aliasing.after(block, i), sim, constraints);
            }
            emitSuccessorClauses(result, functor, headArgs, constraints,
                                 sim, mName, cfg, block, frameAt, context);
        }
    }

    // =========================================================================
    // Successor clause emission
    // =========================================================================

    private static void emitSuccessorClauses(
            List<ClpPlClause> result,
            String functor, List<String> headArgs, List<String> constraints,
            Sim sim, String mName, CFG cfg, BasicBlock block,
            Map<BasicBlock, int[]> frameAt,
            ClpPlContext context) {

        Set<BasicBlock> succs = cfg.successorsOf(block);
        if (succs.isEmpty()) {
            result.add(new ClpPlClause(functor, headArgs,
                                       new ArrayList<>(constraints), new ArrayList<>()));
            return;
        }
        for (BasicBlock succ : succs) {
            int[] sf = frameAt.get(succ);
            int sn = sf != null ? sf[0] : sim.locals.size();
            int sm = sf != null ? sf[1] : sim.stack.size();
            List<String> callArgs = buildCallArgs(sim, sn, sm);
            String body = blockFunctor(mName, succ, context) + "(" + join(callArgs) + ")";
            result.add(new ClpPlClause(functor, headArgs,
                                       new ArrayList<>(constraints), list1(body)));
        }
    }

    // =========================================================================
    // Call clause emission — clauses #5 and #6
    // =========================================================================

    private static void emitCallClauses(
            List<ClpPlClause> result,
            Method method, String mName,
            BasicBlock block, CFG cfg,
            String functor, List<String> headArgs,
            List<String> constraintsBefore,
            Sim simBefore,
            CallInstruction call, List<BytecodeInstruction> tail,
            int callIdx,
            Map<BasicBlock, int[]> frameAt,
            BytecodeCyclicityAnalysis.Result cyclicity,
            BytecodeSharingAnalysis.Result sharing,
            BytecodeAliasingAnalysis.Result aliasing,
            ClpPlContext context,
            CallTargetResolver callResolver) {

        int p = call.getParameterCount();
        int sq = simBefore.stack.size();
        String[] stackArr = simBefore.stack.toArray(new String[0]);
        // Top (p+1) stack elements are the call args: receiver first
        List<String> callArgs = new ArrayList<>();
        int base = sq - (p + 1);
        for (int i = Math.max(0, base); i < sq; i++) callArgs.add(stackArr[i]);

        NC ncAtCall = cyclicity.before(block, callIdx);
        CallTarget target = callResolver.resolve(method, call, callArgs, ncAtCall,
                sharing.before(block, callIdx));
        CallEffectData callEffects = callEffectData(method, call,
                sharing.before(block, callIdx), aliasing.before(block, callIdx),
                simBefore.locals.size(), simBefore.stack.size());

        // === Clause #5: complete call — callee assumed to terminate ===
        String calleeAtom = target.methodFunctor + "(" + join(callArgs) + ")";

        // Post-call state: keep the parent block's variable names for locals and
        // remaining stack (after consuming the call arguments).
        // The fallthrough predicate's head will carry THESE names, so subsequent
        // getfield/store constraints correctly reference the pre-call values.
        Sim simAfter = simBefore.snapshot();
        for (int i = 0; i < call.getActualCount(); i++) if (!simAfter.stack.isEmpty()) simAfter.stack.pollLast();
        if (!"void".equals(call.getReturnType())) {
            simAfter.stack.addLast("T" + (simAfter.fresh[0]++));
        }

        // Build fallthrough head args: parent-block locals + remaining stack
        // (using ACTUAL variable names, not renamed generics, so tail constraints
        //  correctly relate pre-call and post-call values)
        List<String> ftArgs = buildCallArgs(simAfter, simAfter.locals.size(),
                                            simAfter.stack.size());

        // Simulate tail instructions on the post-call state
        List<String> tailCs = new ArrayList<>(constraintsBefore);
        for (int i = 0; i < tail.size(); i++) {
            int instrIdx = callIdx + 1 + i;
            addAliasConstraints(aliasing.before(block, instrIdx), simAfter, tailCs);
            apply(tail.get(i), simAfter, tailCs,
                    cyclicity.before(block, instrIdx), cyclicity.after(block, instrIdx),
                    sharing.fieldWriteAffected(block, instrIdx));
            addAliasConstraints(aliasing.after(block, instrIdx), simAfter, tailCs);
        }

        Set<BasicBlock> succs = cfg.successorsOf(block);
        if (succs.isEmpty()) {
            result.add(new ClpPlClause(functor, headArgs,
                                       new ArrayList<>(constraintsBefore), list1(calleeAtom)));
        } else {
            String ftFunctor = functor + "_k" + callArgs.size() + "_ft";

            List<String> c5body = new ArrayList<>();
            c5body.add(calleeAtom);
            c5body.add(ftFunctor + "(" + join(ftArgs) + ")");
            result.add(new ClpPlClause(functor, headArgs,
                                       new ArrayList<>(constraintsBefore), c5body));

            // Fallthrough clauses: one per successor
            for (BasicBlock succ : succs) {
                int[] sf = frameAt.get(succ);
                int sn = sf != null ? sf[0] : simAfter.locals.size();
                int sm = sf != null ? sf[1] : simAfter.stack.size();
                List<String> succArgs = buildCallArgs(simAfter, sn, sm);
                String succBody = blockFunctor(mName, succ, context) + "(" + join(succArgs) + ")";
                result.add(new ClpPlClause(ftFunctor, ftArgs, tailCs, list1(succBody)));
            }
        }

        // === Clause #6: divergent call — enters callee's first block directly ===
        // Critical soundness addition absent from the legacy system (Def 53 TOPLAS 2010).
        // TODO: use callEffects with ExtendPL when CLP text emission grows a
        // callee-summary composition step.  The extracted sets are tested here
        // so the data contract is stable before the full integration.
        List<String> clause6Body = list1(target.firstBlockFunctor + "(" + join(callArgs) + ")");
        result.add(new ClpPlClause(functor, headArgs,
                                   new ArrayList<>(constraintsBefore), clause6Body));
    }

    // =========================================================================
    // Definite-alias constraints and call-effect auxiliary data
    // =========================================================================

    private static void addAliasConstraints(AliasingState aliases, Sim sim, List<String> cs) {
        if (aliases == null || aliases.size() == 0) return;
        int nLocals = sim.locals.size();
        for (int i = 0; i < aliases.size(); i++) {
            String leftAbs = aliasNameForIndex(i, nLocals);
            if (!isLocalOrStack(leftAbs)) continue;
            String left = mapAliasNameToClp(leftAbs, sim);
            if (left == null) continue;
            for (AliasExpression e : aliases.getAliases(i)) {
                if (!(e instanceof AliasExpression.Var)) continue;
                String rightAbs = ((AliasExpression.Var) e).getName();
                if (!isLocalOrStack(rightAbs) || leftAbs.equals(rightAbs)) continue;
                String right = mapAliasNameToClp(rightAbs, sim);
                if (right == null || left.equals(right)) continue;
                addConstraint(cs, equality(left, right));
            }
        }
    }

    private static boolean isLocalOrStack(String name) {
        return name != null && name.length() > 1
                && (name.charAt(0) == 'l' || name.charAt(0) == 's');
    }

    private static String aliasNameForIndex(int index, int nLocals) {
        return index < nLocals ? "l" + index : "s" + (index - nLocals);
    }

    private static String mapAliasNameToClp(String name, Sim sim) {
        if (name == null || name.length() < 2) return null;
        int idx;
        try {
            idx = Integer.parseInt(name.substring(1));
        } catch (NumberFormatException e) {
            return null;
        }
        if (name.charAt(0) == 'l') {
            return idx >= 0 && idx < sim.locals.size() ? nonZero(sim.locals.get(idx)) : null;
        }
        if (name.charAt(0) == 's') {
            String[] stackArr = sim.stack.toArray(new String[0]);
            return idx >= 0 && idx < stackArr.length ? nonZero(stackArr[idx]) : null;
        }
        if (name.charAt(0) == 't') {
            return idx >= 0 && idx < sim.fresh[0] ? "T" + idx : null;
        }
        return null;
    }

    private static String nonZero(String value) {
        return "0".equals(value) ? null : value;
    }

    private static String equality(String a, String b) {
        return a.compareTo(b) <= 0 ? a + " = " + b : b + " = " + a;
    }

    private static void addConstraint(List<String> cs, String c) {
        if (!cs.contains(c)) cs.add(c);
    }

    static CallEffectData callEffectData(Method caller, CallInstruction call,
                                         Sh sharingAtCall, AliasingState aliasesAtCall,
                                         int callerLocals, int callerStack) {
        int p = call.getParameterCount();
        int x = Math.max(0, callerStack - (p + 1));
        Set<Integer> modifiedParams = modifiedParams(caller, call, p);
        Set<Integer> localShares = new LinkedHashSet<Integer>();
        Set<Integer> stackShares = new LinkedHashSet<Integer>();
        Map<Integer, Integer> localAliases = new LinkedHashMap<Integer, Integer>();
        Map<Integer, Integer> stackAliases = new LinkedHashMap<Integer, Integer>();

        for (int k = 0; k <= p; k++) {
            String param = "s" + (x + k);
            if (modifiedParams.contains(Integer.valueOf(k))) {
                for (int i = 0; i < callerLocals; i++) {
                    if (BytecodeSharingAnalysis.shares(sharingAtCall, "l" + i, param)) {
                        localShares.add(Integer.valueOf(i));
                    }
                }
                for (int i = 0; i < x; i++) {
                    if (BytecodeSharingAnalysis.shares(sharingAtCall, "s" + i, param)) {
                        stackShares.add(Integer.valueOf(i));
                    }
                }
            }
            for (int i = 0; i < callerLocals; i++) {
                if (hasDefiniteAlias(aliasesAtCall, callerLocals, "l" + i, param)) {
                    localAliases.put(Integer.valueOf(i), Integer.valueOf(k));
                }
            }
            for (int i = 0; i < x; i++) {
                if (hasDefiniteAlias(aliasesAtCall, callerLocals, "s" + i, param)) {
                    stackAliases.put(Integer.valueOf(i), Integer.valueOf(k));
                }
            }
        }

        return new CallEffectData(modifiedParams, localShares, stackShares,
                localAliases, stackAliases);
    }

    private static Set<Integer> modifiedParams(Method caller, CallInstruction call, int p) {
        Set<Integer> modified = new LinkedHashSet<Integer>();
        Method callee = null;
        if (caller.getProgram() != null) {
            try {
                callee = caller.getProgram().getMethod(call.getMethodName());
            } catch (IllegalArgumentException ignored) {}
        }
        if (callee == null) {
            for (int k = 0; k <= p; k++) modified.add(Integer.valueOf(k));
            return modified;
        }
        for (BasicBlock block : callee.getCfg().getBlocks()) {
            for (BytecodeInstruction instr : block.getInstructions()) {
                if (instr instanceof StoreInstruction) {
                    int idx = ((StoreInstruction) instr).getIndex();
                    if (idx >= 0 && idx <= p) modified.add(Integer.valueOf(idx));
                }
            }
        }
        return modified;
    }

    private static boolean hasDefiniteAlias(AliasingState aliases, int nLocals,
                                            String a, String b) {
        if (aliases == null) return false;
        int ia = aliasIndex(a, nLocals, aliases.size());
        int ib = aliasIndex(b, nLocals, aliases.size());
        if (ia < 0 || ib < 0) return false;
        return aliases.getAliases(ia).contains(AliasExpression.var(b))
                || aliases.getAliases(ib).contains(AliasExpression.var(a));
    }

    private static int aliasIndex(String name, int nLocals, int size) {
        if (name == null || name.length() < 2) return -1;
        try {
            int idx = Integer.parseInt(name.substring(1));
            if (name.charAt(0) == 'l') return idx < nLocals ? idx : -1;
            if (name.charAt(0) == 's') {
                int pos = nLocals + idx;
                return pos < size ? pos : -1;
            }
        } catch (NumberFormatException ignored) {}
        return -1;
    }

    static final class CallEffectData {
        final Set<Integer> modifiedParams;
        final Set<Integer> localShares;
        final Set<Integer> stackShares;
        final Map<Integer, Integer> localAliases;
        final Map<Integer, Integer> stackAliases;

        CallEffectData(Set<Integer> modifiedParams,
                       Set<Integer> localShares,
                       Set<Integer> stackShares,
                       Map<Integer, Integer> localAliases,
                       Map<Integer, Integer> stackAliases) {
            this.modifiedParams = modifiedParams;
            this.localShares = localShares;
            this.stackShares = stackShares;
            this.localAliases = localAliases;
            this.stackAliases = stackAliases;
        }
    }

    // =========================================================================
    // Instruction simulation
    // =========================================================================

    private static void apply(BytecodeInstruction instr, Sim sim, List<String> cs,
                              NC ncBefore, NC ncAfter, Set<String> fieldWriteAffected) {
        List<String> locals = sim.locals;
        Deque<String> stack = sim.stack;
        int[] fresh = sim.fresh;

        if (instr instanceof LoadInstruction) {
            int idx = ((LoadInstruction) instr).getIndex();
            String var = (idx < locals.size()) ? locals.get(idx) : "L" + idx;
            stack.addLast(var);

        } else if (instr instanceof StoreInstruction) {
            int idx = ((StoreInstruction) instr).getIndex();
            String top = stack.isEmpty() ? ("T" + fresh[0]++) : stack.pollLast();
            while (locals.size() <= idx) locals.add("L" + locals.size());
            locals.set(idx, top);

        } else if (instr instanceof NewInstruction || instr instanceof ConstInstruction) {
            String v = "T" + fresh[0]++;
            cs.add(v + " = 0");
            stack.addLast(v);

        } else if (instr instanceof DupInstruction) {
            String top = stack.isEmpty() ? ("T" + fresh[0]++) : stack.peekLast();
            stack.addLast(top);

        } else if (instr instanceof NegInstruction || instr instanceof OpaqueUnaryInstruction) {
            // pop a number, push its negation. Like sub above, this legacy symbolic
            // builder leaves the result free (a path-length int may be negative).
            if (!stack.isEmpty()) stack.pollLast();
            stack.addLast("T" + fresh[0]++);

        } else if (instr instanceof StackShuffleInstruction) {
            StackShuffleInstruction.apply(((StackShuffleInstruction) instr).getKind(),
                    stack, () -> "T" + fresh[0]++);

        } else if (instr instanceof PopInstruction) {
            int cnt = ((PopInstruction) instr).getCount();
            for (int c = 0; c < cnt && !stack.isEmpty(); c++) stack.pollLast();

        } else if (instr instanceof GetFieldInstruction) {
            GetFieldInstruction gf = (GetFieldInstruction) instr;
            String receiver = stack.isEmpty() ? ("T" + fresh[0]++) : stack.pollLast();
            String fieldVar = "T" + fresh[0]++;
            if (gf.isPrimitiveField()) {
                cs.add(fieldVar + " = 0");
            } else if (isNonCyclic(receiver, ncBefore)) {
                cs.add(receiver + " >= " + fieldVar + " + 1");
                cs.add(fieldVar + " >= 0");
            } else {
                cs.add(fieldVar + " >= 0");
            }
            stack.addLast(fieldVar);

        } else if (instr instanceof PutFieldInstruction) {
            String value = stack.isEmpty() ? null : stack.pollLast();
            String receiver = stack.isEmpty() ? null : stack.pollLast();
            forgetPathLengthUpdatesAfterPutfield(sim, cs, fieldWriteAffected,
                    receiver, value, ncAfter);
            forgetCyclicUpdates(sim, cs, ncBefore, ncAfter);

        } else if (instr instanceof AddInstruction) {
            if (!stack.isEmpty()) stack.pollLast();
            if (!stack.isEmpty()) stack.pollLast();
            String v = "T" + fresh[0]++;
            cs.add(v + " >= 0");
            stack.addLast(v);

        } else if (instr instanceof SubInstruction
                || instr instanceof MulInstruction || instr instanceof DivInstruction || instr instanceof ShlInstruction || instr instanceof ShrInstruction || instr instanceof OpaqueIntOpInstruction) {
            // sub/mul/div: pop two ints, push the result. The result may be
            // negative or non-linear (path-length of an int is its value), so —
            // unlike add — this legacy symbolic builder does NOT assert v >= 0.
            if (!stack.isEmpty()) stack.pollLast();
            if (!stack.isEmpty()) stack.pollLast();
            stack.addLast("T" + fresh[0]++);

        } else if (instr instanceof IncInstruction) {
            IncInstruction inc = (IncInstruction) instr;
            int idx = inc.getIndex();
            if (idx < locals.size()) {
                String oldVar = locals.get(idx);
                String newVar = "T" + fresh[0]++;
                int c = inc.getIncrement();
                cs.add(c >= 0
                        ? newVar + " = " + oldVar + " + " + c
                        : newVar + " = " + oldVar + " - " + (-c));
                cs.add(newVar + " >= 0");
                locals.set(idx, newVar);
            }

        } else if (instr instanceof IfEqOfTypeInstruction) {
            String top = stack.isEmpty() ? ("T" + fresh[0]++) : stack.pollLast();
            cs.add(top + " = 0");

        } else if (instr instanceof IfNeOfTypeInstruction) {
            String top = stack.isEmpty() ? ("T" + fresh[0]++) : stack.pollLast();
            cs.add(top + " >= 1");

        } else if (instr instanceof IfCmpInstruction) {
            if (!stack.isEmpty()) stack.pollLast();

        } else if (instr instanceof ArrayLengthInstruction) {
            String array = stack.isEmpty() ? ("T" + fresh[0]++) : stack.pollLast();
            String v = "T" + fresh[0]++;
            cs.add(v + " = " + array);          // length = array's path-length
            cs.add(v + " >= 0");
            stack.addLast(v);

        } else if (instr instanceof NewArrayInstruction) {
            for (int d = 0; d < ((NewArrayInstruction) instr).getDimensions()
                    && !stack.isEmpty(); d++) stack.pollLast();
            String v = "T" + fresh[0]++;
            cs.add(v + " >= 0");                 // new array length ≥ 0
            stack.addLast(v);

        } else if (instr instanceof ArrayLoadInstruction) {
            if (!stack.isEmpty()) stack.pollLast();   // index
            if (!stack.isEmpty()) stack.pollLast();   // array
            String v = "T" + fresh[0]++;
            if (((ArrayLoadInstruction) instr).isReferenceElement()) cs.add(v + " >= 0");
            stack.addLast(v);

        } else if (instr instanceof ArrayStoreInstruction) {
            for (int d = 0; d < 3 && !stack.isEmpty(); d++) stack.pollLast();

        } else if (instr instanceof GetStaticInstruction) {
            String v = "T" + fresh[0]++;
            if (!((GetStaticInstruction) instr).isPrimitive()) cs.add(v + " >= 0");
            stack.addLast(v);

        } else if (instr instanceof PutStaticInstruction) {
            if (!stack.isEmpty()) stack.pollLast();
        }
    }

    private static void forgetPathLengthUpdates(Sim sim, List<String> cs, Set<String> affected) {
        if (affected == null || affected.isEmpty()) return;

        Map<String, String> replacements = new HashMap<>();
        for (int i = 0; i < sim.locals.size(); i++) {
            String v = sim.locals.get(i);
            String ncName = toCyclicityName(v);
            if (affected.contains(ncName)) {
                sim.locals.set(i, replacementFor(ncName, replacements, sim, cs));
            }
        }

        Deque<String> rebuilt = new ArrayDeque<>();
        for (String v : sim.stack) {
            String ncName = toCyclicityName(v);
            rebuilt.addLast(affected.contains(ncName)
                    ? replacementFor(ncName, replacements, sim, cs)
                    : v);
        }
        sim.stack.clear();
        sim.stack.addAll(rebuilt);
    }

    private static void forgetPathLengthUpdatesAfterPutfield(
            Sim sim, List<String> cs, Set<String> affected,
            String receiver, String value, NC ncAfter) {
        if (affected == null || affected.isEmpty()) return;

        Map<String, String> replacements = new HashMap<>();
        for (int i = 0; i < sim.locals.size(); i++) {
            String v = sim.locals.get(i);
            String ncName = toCyclicityName(v);
            if (affected.contains(ncName)) {
                sim.locals.set(i, replacementForPutfield(
                        ncName, v, receiver, value, ncAfter, replacements, sim, cs));
            }
        }

        Deque<String> rebuilt = new ArrayDeque<>();
        for (String v : sim.stack) {
            String ncName = toCyclicityName(v);
            rebuilt.addLast(affected.contains(ncName)
                    ? replacementForPutfield(
                            ncName, v, receiver, value, ncAfter, replacements, sim, cs)
                    : v);
        }
        sim.stack.clear();
        sim.stack.addAll(rebuilt);
    }

    private static void forgetCyclicUpdates(Sim sim, List<String> cs, NC before, NC after) {
        if (before == null || after == null) return;
        Set<String> lost = new java.util.LinkedHashSet<>(before.getVars());
        lost.removeAll(after.getVars());
        if (lost.isEmpty()) return;

        Map<String, String> replacements = new HashMap<>();
        for (int i = 0; i < sim.locals.size(); i++) {
            String v = sim.locals.get(i);
            String ncName = toCyclicityName(v);
            if (lost.contains(ncName)) {
                sim.locals.set(i, replacementFor(ncName, replacements, sim, cs));
            }
        }

        Deque<String> rebuilt = new ArrayDeque<>();
        for (String v : sim.stack) {
            String ncName = toCyclicityName(v);
            rebuilt.addLast(lost.contains(ncName)
                    ? replacementFor(ncName, replacements, sim, cs)
                    : v);
        }
        sim.stack.clear();
        sim.stack.addAll(rebuilt);
    }

    private static String replacementFor(String ncName, Map<String, String> replacements,
                                         Sim sim, List<String> cs) {
        String existing = replacements.get(ncName);
        if (existing != null) return existing;
        String fresh = "T" + (sim.fresh[0]++);
        replacements.put(ncName, fresh);
        cs.add(fresh + " >= 0");
        return fresh;
    }

    private static String replacementForPutfield(
            String ncName, String oldVar, String receiver, String value, NC ncAfter,
            Map<String, String> replacements, Sim sim, List<String> cs) {
        String fresh = replacementFor(ncName, replacements, sim, cs);
        if (ncAfter == null || !ncAfter.contains(ncName)) return fresh;
        if (oldVar == null || receiver == null || value == null) return fresh;
        if ("0".equals(oldVar) || "0".equals(receiver) || "0".equals(value)) return fresh;
        addConstraint(cs, oldVar + " + " + value + " + 1 >= " + fresh);
        return fresh;
    }

    private static boolean isNonCyclic(String clpVar, NC nc) {
        if (nc == null) return false;
        String name = toCyclicityName(clpVar);
        return name != null && nc.contains(name);
    }

    private static String toCyclicityName(String clpVar) {
        if (clpVar == null || clpVar.length() < 2) return null;
        char p = clpVar.charAt(0);
        String suffix = clpVar.substring(1);
        if ("0".equals(clpVar)) return null;
        if (p == 'L') return "l" + suffix;
        if (p == 'S') return "s" + suffix;
        if (p == 'T') return "t" + suffix;
        return null;
    }

    // =========================================================================
    // Frame count BFS simulation
    // =========================================================================

    /** Simulates instruction effects on (nLocals, mStack) counts, returns exit frame. */
    private static int[] simulateBlockCounts(List<BytecodeInstruction> instrs,
                                              int nLocals, int mStack) {
        for (BytecodeInstruction instr : instrs) {
            if (instr instanceof LoadInstruction) {
                int idx = ((LoadInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
                mStack++;
            } else if (instr instanceof StoreInstruction) {
                int idx = ((StoreInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof NewInstruction
                    || instr instanceof ConstInstruction
                    || instr instanceof DupInstruction) {
                mStack++;
            } else if (instr instanceof StackShuffleInstruction) {
                mStack += ((StackShuffleInstruction) instr).stackDelta();
            } else if (instr instanceof NegInstruction || instr instanceof OpaqueUnaryInstruction) {
                /* net 0 */
            } else if (instr instanceof PopInstruction) {
                mStack = Math.max(0, mStack - ((PopInstruction) instr).getCount());
            } else if (instr instanceof GetFieldInstruction) {
                // pop 1, push 1 — stack depth unchanged
            } else if (instr instanceof PutFieldInstruction) {
                mStack = Math.max(0, mStack - 2);
            } else if (instr instanceof AddInstruction || instr instanceof SubInstruction
                    || instr instanceof MulInstruction || instr instanceof DivInstruction || instr instanceof ShlInstruction || instr instanceof ShrInstruction || instr instanceof OpaqueIntOpInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof IncInstruction) {
                int idx = ((IncInstruction) instr).getIndex();
                nLocals = Math.max(nLocals, idx + 1);
            } else if (instr instanceof IfEqOfTypeInstruction
                    || instr instanceof IfNeOfTypeInstruction
                    || instr instanceof IfCmpInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof ArrayLengthInstruction) {
                /* net 0 */
            } else if (instr instanceof NewArrayInstruction) {
                mStack = Math.max(0, mStack - ((NewArrayInstruction) instr).getDimensions() + 1);
            } else if (instr instanceof ArrayLoadInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof ArrayStoreInstruction) {
                mStack = Math.max(0, mStack - 3);
            } else if (instr instanceof GetStaticInstruction) {
                mStack++;
            } else if (instr instanceof PutStaticInstruction) {
                mStack = Math.max(0, mStack - 1);
            } else if (instr instanceof CallInstruction) {
                CallInstruction call = (CallInstruction) instr;
                mStack = Math.max(0, mStack - call.getActualCount());
                if (!"void".equals(call.getReturnType())) mStack++;
            }
        }
        return new int[]{nLocals, mStack};
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static List<String> headArgsList(int nLocals, int mStack) {
        List<String> args = new ArrayList<>();
        for (int i = 0; i < nLocals; i++) args.add("L" + i);
        for (int i = 0; i < mStack;  i++) args.add("S" + i);
        return args;
    }

    private static List<String> localsArgs(int nLocals) {
        List<String> args = new ArrayList<>();
        for (int i = 0; i < nLocals; i++) args.add("L" + i);
        return args;
    }

    private static List<String> buildCallArgs(Sim sim, int succN, int succM) {
        String[] stackArr = sim.stack.toArray(new String[0]);
        List<String> args = new ArrayList<>();
        for (int i = 0; i < succN; i++)
            args.add(i < sim.locals.size() ? sim.locals.get(i) : "0");
        for (int i = 0; i < succM; i++)
            args.add(i < stackArr.length ? stackArr[i] : "0");
        return args;
    }

    /**
     * Builds fallthrough head constraints by equating generic names (L0/S0…) to
     * the actual variable names in the post-call state.
     */
    private static List<String> remapToGeneric(List<String> ftArgs, Sim sim,
                                                List<String> tailConstraints) {
        List<String> cs = new ArrayList<>(tailConstraints);
        String[] stackArr = sim.stack.toArray(new String[0]);
        for (int i = 0; i < ftArgs.size(); i++) {
            String generic = ftArgs.get(i);
            String actual;
            if (i < sim.locals.size()) {
                actual = sim.locals.get(i);
            } else {
                int si = i - sim.locals.size();
                actual = si < stackArr.length ? stackArr[si] : null;
            }
            if (actual != null && !generic.equals(actual)) {
                cs.add(generic + " = " + actual);
            }
        }
        return cs;
    }

    private static String methodFunctor(String mName, ClpPlContext context) {
        return "m_" + mName + context.suffix();
    }

    static String blockFunctor(String mName, BasicBlock block, ClpPlContext context) {
        return "b_" + mName + "_" + block.getId() + context.suffix();
    }

    static String sanitizeMethodName(String name) {
        return sanitize(name);
    }

    private static String resolveCalleeFirstBlock(String calleeName, Method method,
                                                   CallInstruction call,
                                                   ClpPlContext context) {
        if (method.getProgram() != null) {
            try {
                Method callee = method.getProgram().getMethod(call.getMethodName());
                if (callee != null && callee.getStartBlock() != null) {
                    return blockFunctor(calleeName, callee.getStartBlock(), context);
                }
            } catch (IllegalArgumentException ignored) {}
        }
        return "b_" + calleeName + "_1" + context.suffix();
    }

    private static String blockFunctor(String mName, BasicBlock block) {
        return blockFunctor(mName, block, ClpPlContext.DEFAULT);
    }

    private static String sanitize(String name) {
        return name.replaceAll("[^A-Za-z0-9_]", "_");
    }

    private static String join(List<String> args) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(args.get(i));
        }
        return sb.toString();
    }

    private static List<String> list1(String s) {
        List<String> l = new ArrayList<>();
        l.add(s);
        return l;
    }

    // =========================================================================
    // Mutable simulation state
    // =========================================================================

    /** Mutable simulation state: locals list + stack deque + shared fresh counter. */
    private static final class Sim {
        final List<String> locals;
        final Deque<String> stack;
        final int[] fresh;

        Sim(int nLocals, int mStack, int[] fresh) {
            this.locals = new ArrayList<>();
            for (int i = 0; i < nLocals; i++) locals.add("L" + i);
            this.stack = new ArrayDeque<>();
            for (int i = 0; i < mStack; i++) stack.addLast("S" + i);
            this.fresh = fresh;
        }

        private Sim(List<String> locals, Deque<String> stack, int[] fresh) {
            this.locals = locals;
            this.stack  = stack;
            this.fresh  = fresh;
        }

        /** Deep copy of locals and stack; shares the fresh counter. */
        Sim snapshot() {
            return new Sim(new ArrayList<>(locals), new ArrayDeque<>(stack), fresh);
        }
    }
}
