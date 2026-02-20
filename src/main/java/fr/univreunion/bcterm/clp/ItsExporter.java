package fr.univreunion.bcterm.clp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.BytecodeAliasingAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityEffects;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis;
import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Builds one whole-program, <em>context-sensitive</em> {@link IntegerTransitionSystem}
 * — the structured pivot the iRankFinder / KoAT backends consume (printed via
 * {@link fr.univreunion.bcterm.its.KoatPrinter}).
 *
 * <p>Each method is emitted once per analysis context it is reached in (the same
 * contexts {@link ClpPlExporter} computes for the cTI export: acyclic-input /
 * disjointness specialisations). A call transitions to its callee's entry location
 * in the call-site context, so an acyclicity guarantee at the caller (e.g. passing
 * a freshly-built list) reaches the callee, whose path-length decrease is then
 * strict and rankable. An inter-procedurally divergent callee is a non-terminating
 * ITS path (sound for termination). The CLP(PL)/cTI export is unchanged and remains
 * the paper-faithful artifact.
 */
public final class ItsExporter {

    private ItsExporter() {}

    /** The whole-program ITS plus, per method, the DEFAULT-context entry functor to start from. */
    public static final class Result implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        public final IntegerTransitionSystem its;
        public final Map<String, String> entryByMethod;
        /**
         * For a method whose closed-world guaranteed input context (the meet over its
         * in-program call sites) is non-trivial AND distinct from its DEFAULT entry: the
         * start functor of that guaranteed-context sub-system. Proving it is an
         * UNCONDITIONAL whole-program termination proof (every actual entry satisfies the
         * meet), so a verdict/certificate from it is reported plainly, not "acyclic
         * inputs". Absent for methods with no such refinement.
         */
        public final Map<String, String> guaranteedEntryByMethod;

        Result(IntegerTransitionSystem its, Map<String, String> entryByMethod,
                Map<String, String> guaranteedEntryByMethod) {
            this.its = its;
            this.entryByMethod = entryByMethod;
            this.guaranteedEntryByMethod = guaranteedEntryByMethod;
        }
    }

    public static Result export(Program program) {
        return export(program, Collections.<String>emptySet(), null);
    }

    /**
     * Whole-program ITS with the RaTI-backed clause-(6) drop applied. A divergent
     * call edge into a callee whose {@code functorBase()} is in {@code droppableCallees}
     * is omitted: that callee's DEFAULT (worst-case) sub-system was already certified
     * terminating, so it can never diverge and the edge models an infeasible path —
     * removing it keeps the ITS a sound over-approximation while letting a straight-line
     * caller rank (e.g. Diff.main, whose only edge was the divergent call into Diff.dif).
     * When {@code candidateSink} is non-null every in-program callee {@code functorBase()}
     * is recorded into it (the set whose DEFAULT sub-systems the driver should certify);
     * pass an empty drop set with a sink for a pure collecting pass.
     */
    public static Result export(Program program, Set<String> droppableCallees, Set<String> candidateSink) {
        Map<Method, Integer> initLocals = ClpPlExporter.computeInitLocals(program);
        CyclicityEffects.Summary cycEffects =
                CyclicityEffects.compute(program, ClpPlExporter.initLocalsByName(initLocals));
        Map<Method, Set<ClpPlContext>> contexts =
                ClpPlExporter.computeContexts(program, initLocals, cycEffects);
        // When the whole program never builds a cyclic heap structure, no reference
        // value can be cyclic — so a method's reference inputs are unconditionally
        // acyclic, discharging the speculative acyclic-input assumption. This makes a
        // list/tree traversal's getfield spine decrease strict (Def 37) even for a
        // method rooted at its own entry (an externally-callable find/size/contains),
        // without which the back-edge stays non-strict and the loop is unrankable. The
        // per-method cyclicity analysis still re-taints values from putfields, statics
        // and unknown callees, so only the input assumption is relaxed.
        boolean acyclicHeap = !cycEffects.buildsCyclicHeap;
        // Closed-world per-method guaranteed input context (meet over its call sites).
        // Exported as an extra start functor so the verdict/certify path can prove the
        // method UNCONDITIONALLY where only a possibly-cyclic input blocked the default
        // context (e.g. Sharing.iter: its sole caller passes an acyclic receiver even
        // though a cyclic structure exists elsewhere in the program).
        Map<Method, ClpPlContext> guaranteed =
                ClpPlExporter.guaranteedInputContexts(program, initLocals, cycEffects);
        for (Map.Entry<Method, ClpPlContext> e : guaranteed.entrySet()) {
            Set<ClpPlContext> set = contexts.get(e.getKey());
            if (set != null) set.add(e.getValue());   // ensure its sub-system is built
        }
        ClpPlRelationBuilder.CallTargetResolver resolver =
                ClpPlExporter.callResolver(program, initLocals);
        // Def 50/51 callee return summaries — the SAME table the CLP(PL) export uses,
        // so the ITS composed-call continuation guard matches the .pl clause exactly.
        Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> returnSummaries =
                ReturnSummaries.compute(program, initLocals, cycEffects, contexts, resolver);

        // Uniform global frame: KoAT requires one arity for every function symbol.
        int frameLocals = 0, frameStack = 0;
        for (Method m : program.getMethods().values()) {
            if (m.isUnsupported()) continue;
            Integer loc = initLocals.get(m);
            if (loc == null) continue;
            int[] fs = PolyClpRelationBuilder.frameSize(program, m, loc.intValue());
            frameLocals = Math.max(frameLocals, fs[0]);
            frameStack = Math.max(frameStack, fs[1]);
        }

        IntegerTransitionSystem its = new IntegerTransitionSystem("program", "");
        Map<String, String> entryByMethod = new LinkedHashMap<String, String>();
        Map<String, String> guaranteedEntryByMethod = new LinkedHashMap<String, String>();
        for (Method method : program.getMethods().values()) {
            if (method.isUnsupported()) continue;   // not modelled — no ITS body / entry
            Integer locArg = initLocals.get(method);
            if (locArg == null) continue;
            int locals = locArg.intValue();

            List<ClpPlContext> ordered = new ArrayList<ClpPlContext>(contexts.get(method));
            Collections.sort(ordered);
            try {
                for (ClpPlContext ctx : ordered) {
                    BytecodeSharingAnalysis.Result sharing =
                            BytecodeSharingAnalysis.analyze(method, locals, ClpPlExporter.maySharePairs(locals, ctx));
                    Set<Integer> ncInputs = ctx.nonCyclicInputs();
                    if (acyclicHeap) {
                        ncInputs = new LinkedHashSet<Integer>(ncInputs);
                        ncInputs.addAll(ClpPlExporter.referenceInputLocals(method));
                    }
                    BytecodeCyclicityAnalysis.Result cyclicity =
                            BytecodeCyclicityAnalysis.analyze(method, locals, ncInputs, sharing, cycEffects);
                    BytecodeAliasingAnalysis.Result aliasing =
                            BytecodeAliasingAnalysis.analyze(method, locals);
                    BytecodeTypeAnalysis.Result typing =
                            BytecodeTypeAnalysis.analyze(method, locals);

                    PolyClpRelationBuilder.addMethodToIts(its, method, locals, frameLocals, frameStack,
                            cyclicity, sharing, aliasing, typing, ctx, resolver, program,
                            cycEffects, returnSummaries, droppableCallees, candidateSink);
                }
            } catch (RuntimeException ex) {
                // Second-line fail-safe (see ClpPlExporter): a body the opcode check
                // failed to flag. Skip its entry registration; orphan transitions are
                // unreachable from any start functor and thus harmless.
                method.markUnsupported("analysis failed (" + ex.getClass().getSimpleName()
                        + (ex.getMessage() != null ? ": " + ex.getMessage() : "") + ")");
                continue;
            }

            BasicBlock entry = entryBlock(method);
            if (entry != null) {
                entryByMethod.put(method.presentationName(), ClpPlRelationBuilder.blockFunctor(
                        method.functorBase(), entry, ClpPlContext.DEFAULT));
                ClpPlContext g = guaranteed.get(method);
                if (g != null) {
                    guaranteedEntryByMethod.put(method.presentationName(),
                            ClpPlRelationBuilder.blockFunctor(method.functorBase(), entry, g));
                }
            }
        }
        // The shared non-terminating sink a call to an unanalysable (unsupported)
        // in-program callee diverges into (audit S1 / A1). Harmless if unreferenced.
        PolyClpRelationBuilder.addDivergentSink(its, frameLocals, frameStack);
        return new Result(its, entryByMethod, guaranteedEntryByMethod);
    }

    private static BasicBlock entryBlock(Method method) {
        if (method.getStartBlock() != null) return method.getStartBlock();
        List<BasicBlock> blocks = method.getCfg().getBlocks();
        return blocks.isEmpty() ? null : blocks.get(0);
    }
}
