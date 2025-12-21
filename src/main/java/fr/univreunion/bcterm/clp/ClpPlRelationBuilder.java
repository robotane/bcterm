package fr.univreunion.bcterm.clp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.AliasExpression;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.aliasing.BytecodeAliasingAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.NC;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.sharing.Sh;
import fr.univreunion.bcterm.bytecode.CallInstruction;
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
    // Live API: call-effect summary (used by ClpPlExporter/PolyClpRelationBuilder
    // call wiring and its test) + functor naming. The legacy symbolic clause
    // builder (build()/buildBlockClauses/apply/Sim/simulateBlockCounts) was dead
    // (no caller) and has been removed; the polyhedral PolyClpRelationBuilder is
    // the live builder.
    // =========================================================================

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


    static String blockFunctor(String mName, BasicBlock block, ClpPlContext context) {
        return "b_" + mName + "_" + block.getId() + context.suffix();
    }

    static String sanitizeMethodName(String name) {
        return sanitize(name);
    }


    private static String sanitize(String name) {
        return name.replaceAll("[^A-Za-z0-9_]", "_");
    }


}
