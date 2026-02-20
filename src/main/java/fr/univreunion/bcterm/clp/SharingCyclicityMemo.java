package fr.univreunion.bcterm.clp;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityEffects;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.program.Method;

/**
 * Per-export memo of the intraprocedural sharing and cyclicity fixpoints.
 *
 * <p>Both analyses are <em>pure</em> functions of their inputs: sharing of
 * {@code (method CFG, locals, maySharePairs)} and cyclicity of
 * {@code (method CFG, locals, ncInputs, sharing, cycEffects)}. The whole-jar
 * exporter recomputes them up to four times per {@code (method, context)} —
 * context discovery ({@link ClpPlExporter#discoverCallContexts}), the
 * guaranteed-context meet ({@link ClpPlExporter#guaranteedInputContexts}), the
 * return-summary fixpoint ({@link ReturnSummaries}) and clause/ITS emission
 * ({@link ClpPlExporter}/{@link ItsExporter}). Each fixpoint is rerun from
 * scratch with no reuse, which dominates the export CPU budget on large jars.
 *
 * <p>This memo collapses those to one fixpoint each. The cached {@link
 * BytecodeSharingAnalysis.Result}/{@link BytecodeCyclicityAnalysis.Result} are
 * deeply immutable (their constructors take unmodifiable defensive copies), so
 * handing the same instance to several call sites is byte-identical to a fresh
 * computation — no caller mutates a result.
 *
 * <h2>Scope and soundness of the key</h2>
 * <ul>
 *   <li><b>Sharing</b> is keyed by {@code (method, context)}: {@code locals} is
 *       fixed per method ({@code initLocals.get(method)}) and the may-share seed
 *       is a pure function of {@code (locals, context)}
 *       ({@link ClpPlExporter#maySharePairs}).</li>
 *   <li><b>Cyclicity</b> is keyed by {@code (method, context, ncInputs)}: the
 *       {@code context} fixes the {@code sharing} input (itself memoised by
 *       {@code (method, context)}) and {@code ncInputs} captures the two
 *       per-site variants (plain {@code context.nonCyclicInputs()} vs. the
 *       acyclic-heap augmentation with {@code referenceInputLocals}).</li>
 * </ul>
 *
 * <p>The whole-program {@link CyclicityEffects.Summary} is recomputed once per
 * export and threaded, unchanged, through every phase; cyclicity depends on it.
 * It therefore doubles as the <em>scope token</em>: the first call of a new
 * export observes a fresh {@code Summary} instance, which flushes both maps.
 * This bounds memory to one export's working set and makes cross-export reuse
 * impossible, so a program mutation between exports (e.g. a method marked
 * unsupported, which can shift {@code buildsCyclicHeap}) can never return a
 * stale result. Within one export the token is identical, so all four phases
 * share the single fixpoint.
 */
final class SharingCyclicityMemo {

    private SharingCyclicityMemo() {}

    /**
     * Validation escape hatch: {@code -Dbcterm.memoBypass=true} recomputes every
     * fixpoint and never consults the cache, so a corpus run with the flag set is
     * the un-memoised baseline for a byte-identical diff against the memoised run
     * on the very same binary. Off in production.
     */
    private static final boolean BYPASS = Boolean.getBoolean("bcterm.memoBypass");

    /** Scope token: the current export's whole-program cyclicity-effects summary. */
    private static CyclicityEffects.Summary scope;

    private static final Map<Method, Map<ClpPlContext, BytecodeSharingAnalysis.Result>> SHARING =
            new LinkedHashMap<Method, Map<ClpPlContext, BytecodeSharingAnalysis.Result>>();

    private static final Map<Method, Map<ClpPlContext, Map<String, BytecodeCyclicityAnalysis.Result>>> CYCLICITY =
            new LinkedHashMap<Method, Map<ClpPlContext, Map<String, BytecodeCyclicityAnalysis.Result>>>();

    /** Flush both maps when a new export pass (a distinct {@code Summary}) begins. */
    private static void enterScope(CyclicityEffects.Summary cycEffects) {
        if (cycEffects != scope) {
            SHARING.clear();
            CYCLICITY.clear();
            scope = cycEffects;
        }
    }

    static synchronized BytecodeSharingAnalysis.Result sharing(
            Method method, int locals, ClpPlContext context, CyclicityEffects.Summary cycEffects) {
        if (BYPASS) {
            return BytecodeSharingAnalysis.analyze(method, locals, ClpPlExporter.maySharePairs(locals, context));
        }
        enterScope(cycEffects);
        Map<ClpPlContext, BytecodeSharingAnalysis.Result> byCtx = SHARING.get(method);
        if (byCtx == null) {
            byCtx = new LinkedHashMap<ClpPlContext, BytecodeSharingAnalysis.Result>();
            SHARING.put(method, byCtx);
        }
        BytecodeSharingAnalysis.Result r = byCtx.get(context);
        if (r == null) {
            r = BytecodeSharingAnalysis.analyze(method, locals, ClpPlExporter.maySharePairs(locals, context));
            byCtx.put(context, r);
        }
        return r;
    }

    static synchronized BytecodeCyclicityAnalysis.Result cyclicity(
            Method method, int locals, ClpPlContext context, Set<Integer> ncInputs,
            BytecodeSharingAnalysis.Result sharing, CyclicityEffects.Summary cycEffects) {
        if (BYPASS) {
            return BytecodeCyclicityAnalysis.analyze(method, locals, ncInputs, sharing, cycEffects);
        }
        enterScope(cycEffects);
        Map<ClpPlContext, Map<String, BytecodeCyclicityAnalysis.Result>> byCtx = CYCLICITY.get(method);
        if (byCtx == null) {
            byCtx = new LinkedHashMap<ClpPlContext, Map<String, BytecodeCyclicityAnalysis.Result>>();
            CYCLICITY.put(method, byCtx);
        }
        Map<String, BytecodeCyclicityAnalysis.Result> byNc = byCtx.get(context);
        if (byNc == null) {
            byNc = new LinkedHashMap<String, BytecodeCyclicityAnalysis.Result>();
            byCtx.put(context, byNc);
        }
        String ncKey = new TreeSet<Integer>(ncInputs).toString();
        BytecodeCyclicityAnalysis.Result r = byNc.get(ncKey);
        if (r == null) {
            r = BytecodeCyclicityAnalysis.analyze(method, locals, ncInputs, sharing, cycEffects);
            byNc.put(ncKey, r);
        }
        return r;
    }
}
