package fr.univreunion.bcterm.clp;

import java.util.LinkedHashMap;
import java.util.Map;

import fr.univreunion.bcterm.analysis.aliasing.BytecodeAliasingAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityEffects;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis;
import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Builds an {@link IntegerTransitionSystem} per method of a program, the
 * structured pivot the iRankFinder / KoAT backends consume (printed via
 * {@link fr.univreunion.bcterm.its.KoatPrinter}). The CLP(PL)/cTI export
 * ({@link ClpPlExporter}) is unchanged and remains the paper-faithful artifact;
 * this is the parallel, non-inlined path for the more powerful backends.
 *
 * <p>Methods are analysed in the DEFAULT context only (the per-call-site context
 * refinement of {@link ClpPlExporter} matters for the interprocedural CLP
 * delegation, which the ITS v1 over-approximates by havocing call blocks).
 */
public final class ItsExporter {

    private ItsExporter() {}

    /** @return method functor (e.g. {@code "m_main_exc_var"}) → its transition system. */
    public static Map<String, IntegerTransitionSystem> export(Program program) {
        Map<Method, Integer> initLocals = ClpPlExporter.computeInitLocals(program);
        CyclicityEffects.Summary cycEffects =
                CyclicityEffects.compute(program, ClpPlExporter.initLocalsByName(initLocals));

        Map<String, IntegerTransitionSystem> out =
                new LinkedHashMap<String, IntegerTransitionSystem>();
        for (Method method : program.getMethods().values()) {
            Integer locals = initLocals.get(method);
            if (locals == null) continue;
            out.put(method.getName(), buildFor(method, locals.intValue(), cycEffects));
        }
        return out;
    }

    /** Builds the transition system for a single method (DEFAULT context). */
    public static IntegerTransitionSystem buildFor(Method method, int locals,
            CyclicityEffects.Summary cycEffects) {
        ClpPlContext ctx = ClpPlContext.DEFAULT;
        BytecodeSharingAnalysis.Result sharing =
                BytecodeSharingAnalysis.analyze(method, locals, ClpPlExporter.maySharePairs(locals, ctx));
        BytecodeCyclicityAnalysis.Result cyclicity =
                BytecodeCyclicityAnalysis.analyze(method, locals, ctx.nonCyclicInputs(), sharing, cycEffects);
        BytecodeAliasingAnalysis.Result aliasing =
                BytecodeAliasingAnalysis.analyze(method, locals);
        BytecodeTypeAnalysis.Result typing =
                BytecodeTypeAnalysis.analyze(method, locals);
        return PolyClpRelationBuilder.buildIts(method, locals, cyclicity, sharing, aliasing, typing, ctx);
    }
}
