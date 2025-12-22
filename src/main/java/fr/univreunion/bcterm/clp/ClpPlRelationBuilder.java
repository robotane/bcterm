package fr.univreunion.bcterm.clp;

import java.util.List;

import fr.univreunion.bcterm.analysis.cyclicity.NC;
import fr.univreunion.bcterm.analysis.sharing.Sh;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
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
    // Live API: predicate-functor naming, shared by the polyhedral
    // PolyClpRelationBuilder, ItsExporter, and ClpPlExporter. The legacy symbolic
    // clause builder (build()/apply/Sim/simulateBlockCounts) and the legacy
    // call-effect summary (callEffectData) were dead/test-only and have been
    // removed; the live call-effect logic lives in PolyClpRelationBuilder /
    // ReturnSummaries.
    // =========================================================================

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
