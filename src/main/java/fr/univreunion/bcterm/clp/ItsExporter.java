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
import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.ItsLinearConstraint;
import fr.univreunion.bcterm.its.ItsLinearExpression;
import fr.univreunion.bcterm.its.ItsLocation;
import fr.univreunion.bcterm.its.ItsReachability;
import fr.univreunion.bcterm.its.ItsTransition;
import fr.univreunion.bcterm.its.ItsVars;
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

        /**
         * Drop-independent pre-buildLoop state, set in-process by {@link #buildFrom} so the
         * divergentDrop refinement can re-export with drops WITHOUT recomputing the
         * ReturnSummaries fixpoint. Transient: the fork's serialized Result omits it (the
         * child already refined), and a deserialized Result never re-refines.
         */
        public transient BuildState state;

        /** Cache making {@link #attachNumericPreconditions} idempotent: the verdict loop
         *  and the proof exporter both ask for the numeric entries, and a second attach
         *  would add duplicate guarded locations. Null until first computed. Serialised
         *  ON PURPOSE (unlike {@link #state}): the export-fork child attaches the numeric
         *  entries before writing the payload, and this field carries them to the parent —
         *  whose {@code state} is null, so it could never recompute them itself. */
        Map<String, NumericEntry> numericEntries;

        /**
         * Location functor → owning method {@code presentationName()}, across ALL contexts
         * (every fragment claims the locations it emits). Authoritative ownership — not
         * derivable by parsing the functor, whose method-name segment can itself contain
         * underscores. Used by the bottom-up summary order ({@code -Dbcterm.bottomUpSummary})
         * to build the method call graph and the per-method cut set. Inert otherwise.
         */
        public Map<String, String> methodByLocation = Collections.emptyMap();

        /**
         * Context-specialised entry functors ({@code <entry>__nc…__sj…}) whose fragment
         * was actually built, across all methods. A location matching that shape but
         * absent here is DANGLING: it exists only as a caller's clause-5 descent-edge
         * target (the emission-side CHA/context derivation is broader than the
         * context-discovery fixpoint), has no outgoing rules, and probing it proves an
         * empty sub-system. Used by the acyclic-inputs tier audit/guard.
         */
        public Set<String> builtSpecEntries = Collections.emptySet();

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
        // 3-process pre-pass (P2 builder): if the summary process P1 shipped a finalised table,
        // inject it and skip the ~3–4 GB fixpoint; otherwise compute state normally.
        Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> inj = injectedSummaries;
        BuildState st = inj != null ? computeStateWithSummaries(program, inj) : computeState(program);
        return buildFrom(st, droppableCallees, candidateSink, true);
    }

    /**
     * Whole-program pre-buildLoop state — a pure function of {@code program}, independent of
     * the clause-(6) drop set. Computing it (notably the {@link ReturnSummaries} fixpoint) is
     * the bulk of export wall-clock at whole-jar scale (~57% on scrabbly). The divergentDrop
     * refinement REUSES the same instance for its drop re-export ({@link #buildFrom}) instead
     * of recomputing the fixpoint: none of these values depend on the drops (a drop only
     * suppresses a divergent edge at emission), so the re-exported ITS is byte-identical.
     */
    public static final class BuildState {
        final Program program;
        final Map<Method, Integer> initLocals;
        final CyclicityEffects.Summary cycEffects;
        final Map<Method, Set<ClpPlContext>> contexts;
        final Map<Method, ClpPlContext> guaranteed;
        final Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> returnSummaries;
        final ClpPlRelationBuilder.CallTargetResolver resolver;
        final boolean acyclicHeap;
        final int frameLocals, frameStack;
        final double msCyc, msCtx, msGuar, msSum, msFrame;
        BuildState(Program program, Map<Method, Integer> initLocals,
                CyclicityEffects.Summary cycEffects, Map<Method, Set<ClpPlContext>> contexts,
                Map<Method, ClpPlContext> guaranteed,
                Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> returnSummaries,
                ClpPlRelationBuilder.CallTargetResolver resolver, boolean acyclicHeap,
                int frameLocals, int frameStack,
                double msCyc, double msCtx, double msGuar, double msSum, double msFrame) {
            this.program = program; this.initLocals = initLocals; this.cycEffects = cycEffects;
            this.contexts = contexts; this.guaranteed = guaranteed;
            this.returnSummaries = returnSummaries; this.resolver = resolver;
            this.acyclicHeap = acyclicHeap; this.frameLocals = frameLocals; this.frameStack = frameStack;
            this.msCyc = msCyc; this.msCtx = msCtx; this.msGuar = msGuar;
            this.msSum = msSum; this.msFrame = msFrame;
        }
    }

    // Julia Fig.16-style phase split (diagnostics only, populated under -Dbcterm.timeExport
    // / -Dbcterm.timeMethods). PA = the preliminary analyses (sharing + cyclicity + aliasing
    // + typing); PL = the path-length ITS build (addMethodToIts). Accumulated as summed
    // per-method WORK (nanos added from every worker thread), so on a parallel build the sum
    // exceeds wall-clock but matches Julia's sequential single-thread phase time. Populated
    // only by the in-process build (a forked export accumulates in the child JVM).
    private static final java.util.concurrent.atomic.LongAdder paNanos =
            new java.util.concurrent.atomic.LongAdder();
    private static final java.util.concurrent.atomic.LongAdder plNanos =
            new java.util.concurrent.atomic.LongAdder();
    /** Global pre-pass phase times of the last {@link #buildFrom} (ms): cyclicity / return summaries. */
    private static volatile double lastGlobalPaMs, lastGlobalPlMs;

    /**
     * -Dbcterm.skipAcyclicFragments=&lt;file&gt; (acyclic-fragment pruning): presentation
     * names (one per line; a leading "trivial :" from {@code -Dbcterm.acyclicList} is stripped)
     * of methods whose per-method fragment is emitted as a SKELETON — identical structure
     * (locations, order, edges, context-specialised callee-entry names), empty guards, havoc
     * updates, zero Apron compose. Intended input: the SAFE set dumped by
     * {@code -Dbcterm.plAttribution -Dbcterm.dumpSafeSkip} (acyclic-trivial AND not
     * forward-reachable from any cycle-reaching location), for which the skeleton is
     * byte-identical by construction (see {@link PolyItsEmitter#addMethodToIts}). Loaded
     * once; empty/unset means build everything.
     */
    private static volatile Set<String> skipFragments;   // null = not yet loaded
    private static Set<String> skipFragmentSet() {
        Set<String> s = skipFragments;
        if (s != null) return s;
        s = new LinkedHashSet<String>();
        String path = System.getProperty("bcterm.skipAcyclicFragments");
        if (path != null && !path.isEmpty()) {
            try {
                for (String line : java.nio.file.Files.readAllLines(java.nio.file.Paths.get(path))) {
                    String n = line.trim();
                    int c = n.indexOf(':');            // strip "trivial : " / "cyclic : " prefixes
                    if (c >= 0 && n.substring(0, c).trim().matches("[a-z]+")) n = n.substring(c + 1).trim();
                    if (!n.isEmpty()) s.add(n);
                }
            } catch (java.io.IOException e) {
                System.err.println("[BCTerm] WARNING: cannot read skipAcyclicFragments file '"
                        + path + "': " + e.getMessage());
            }
        }
        skipFragments = s;
        return s;
    }

    /** Preliminary-analysis work (sharing+cyclicity+aliasing+typing), summed over methods, ms. */
    public static double paLocalMillis() { return paNanos.sum() * 1e-6; }
    /** Path-length ITS-build work (addMethodToIts), summed over methods, ms. */
    public static double plLocalMillis() { return plNanos.sum() * 1e-6; }
    /** Julia PA = global cyclicity fixpoint + per-method preliminary analyses (ms). */
    public static double paMillis() { return lastGlobalPaMs + paLocalMillis(); }
    /** Julia PL = global return-summary fixpoint + per-method path-length build (ms). */
    public static double plMillis() { return lastGlobalPlMs + plLocalMillis(); }

    /** Compute the drop-independent pre-buildLoop {@link BuildState} (see its javadoc). */
    public static BuildState computeState(Program program) {
        return computeStateImpl(program, null);
    }

    /**
     * As {@link #computeState} but INJECTS a precomputed return-summary table instead of running
     * the {@link ReturnSummaries} fixpoint (the 3-process pre-pass: the fixpoint — the ~3–4 GB
     * off-heap bulk of both wall-clock and native memory — runs once in the summary process P1
     * and its finalised table is shipped here, to the fragment builder P2, so P2 never allocates
     * it). Every other pre-buildLoop value (cyclicity, contexts, resolver, frame) is a
     * deterministic pure function of {@code program}, so P2 recomputes it locally and it is
     * byte-identical to P1's — which is exactly why the injected summaries' functor keys
     * ({@code m_ + functorBase + context.suffix()}) line up with the build. The injected table
     * MUST be the one {@code compute()} produced for this program (e.g. round-tripped through
     * {@link fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron#toSerial}).
     */
    public static BuildState computeStateWithSummaries(Program program,
            Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> injectedSummaries) {
        return computeStateImpl(program, injectedSummaries);
    }

    /**
     * The 3-process summary process P1: runs the pre-buildLoop state (its bulk being the
     * {@link ReturnSummaries} fixpoint) and returns ONLY the finalised return-summary table in
     * process-portable wire form, to be shipped to the fragment builders P2. The cheap
     * deterministic values (cyclicity/contexts/resolver/frame) are dropped — P2 recomputes them
     * locally, byte-identically. This is the producer side of {@link #setInjectedSummaries}.
     */
    public static java.util.HashMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm>
            computeSummarySnapshot(Program program) {
        return serializeSummaries(computeState(program).returnSummaries);
    }

    private static BuildState computeStateImpl(Program program,
            Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> injectedSummaries) {
        long t0 = System.nanoTime();
        Map<Method, Integer> initLocals = ClpPlExporter.computeInitLocals(program);
        CyclicityEffects.Summary cycEffects =
                CyclicityEffects.compute(program, ClpPlExporter.initLocalsByName(initLocals));
        long tCyc = System.nanoTime();
        Map<Method, Set<ClpPlContext>> contexts =
                ClpPlExporter.computeContexts(program, initLocals, cycEffects);
        long tCtx = System.nanoTime();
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
        long tGuar = System.nanoTime();
        ClpPlRelationBuilder.CallTargetResolver resolver =
                ClpPlExporter.callResolver(program, initLocals, contexts);
        // Def 50/51 callee return summaries — the SAME table the CLP(PL) export uses,
        // so the ITS composed-call continuation guard matches the .pl clause exactly.
        // The 3-process pre-pass injects an already-finalised table (shipped from P1) so the
        // fragment builder P2 skips this ~3–4 GB off-heap fixpoint; otherwise run it here.
        Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> returnSummaries =
                injectedSummaries != null ? injectedSummaries
                : ReturnSummaries.compute(program, initLocals, cycEffects, contexts, resolver);
        long tSum = System.nanoTime();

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
        long tFrameEnd = System.nanoTime();
        double msPre = 1e-6;
        return new BuildState(program, initLocals, cycEffects, contexts, guaranteed,
                returnSummaries, resolver, acyclicHeap, frameLocals, frameStack,
                (tCyc - t0) * msPre, (tCtx - tCyc) * msPre, (tGuar - tCtx) * msPre,
                (tSum - tGuar) * msPre, (tFrameEnd - tSum) * msPre);
    }

    /**
     * Build the whole-program ITS from a precomputed {@link BuildState}, applying the
     * clause-(6) {@code droppableCallees} drop at edge emission. {@code freshState} is true
     * when {@code st} was just computed for this call (its pre-buildLoop phase timings are
     * reported) and false when {@code st} is REUSED by the divergentDrop re-export (those
     * phases were paid once on the first pass, so they are reported as 0 with reused=true).
     */
    public static Result buildFrom(BuildState st, Set<String> droppableCallees,
            Set<String> candidateSink, boolean freshState) {
        final boolean TIME = Boolean.getBoolean("bcterm.timeExport");
        // Reset the per-method PA/PL accumulators for this build and record the global
        // pre-pass phases (cyclicity -> PA, return summaries -> PL) of the state being used.
        paNanos.reset(); plNanos.reset();
        lastGlobalPaMs = freshState ? st.msCyc : 0.0;
        lastGlobalPlMs = freshState ? st.msSum : 0.0;
        final Program program = st.program;
        final Map<Method, Integer> initLocals = st.initLocals;
        final int frameLocals = st.frameLocals, frameStack = st.frameStack;
        final CyclicityEffects.Summary cycEffects = st.cycEffects;
        final Map<Method, Set<ClpPlContext>> contexts = st.contexts;
        final Map<Method, ClpPlContext> guaranteed = st.guaranteed;
        final Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> returnSummaries = st.returnSummaries;
        final ClpPlRelationBuilder.CallTargetResolver resolver = st.resolver;
        final boolean acyclicHeap = st.acyclicHeap;

        IntegerTransitionSystem its = new IntegerTransitionSystem("program", "");
        Map<String, String> entryByMethod = new LinkedHashMap<String, String>();
        Map<String, String> guaranteedEntryByMethod = new LinkedHashMap<String, String>();

        // T2 multicore (OPT-IN, EXPERIMENTAL — default is sequential): each method's
        // path-length transitions are built independently (the polyhedral compose work is
        // a pure function of its own (method, context) inputs and only WRITES into the
        // ITS). Build every method into its own fragment ITS on a worker pool, then merge
        // the fragments back in the original method iteration order; the merge replays each
        // fragment's locations and transitions in order, so the global ITS is byte-identical
        // to the sequential build (A/B-validated 24/24 on the julia09 corpus).
        //
        // WHY OFF BY DEFAULT: the per-method work is byte-identical and the resolution
        // memos are thread-safe, BUT the underlying Apron layer is not safe to drive from
        // several threads at whole-jar scale. PLPolyhedron.ENV_CACHE shares one native
        // Environment object across threads, and Polka's pk_to_lincons_array is not
        // reentrant on a shared environment — a parallel export of google-java-format
        // (~1200 methods) SIGSEGVs in libjapron, on top of an N×-the-working-set native-RAM
        // OOM. Until the Apron sharing is made per-thread (or the export is parallelised at
        // the PROCESS level instead), -Dbcterm.exportThreads>1 is for experimentation on
        // small/medium inputs only. The default (and every shipped verdict path) stays
        // sequential and crash-free.
        final int FL = frameLocals, FS = frameStack;
        final boolean acyclic = acyclicHeap;
        final Map<Method, Set<ClpPlContext>> ctxs = contexts;
        final Map<Method, ClpPlContext> guar = guaranteed;
        final Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> retSums = returnSummaries;
        final ClpPlRelationBuilder.CallTargetResolver res = resolver;
        final CyclicityEffects.Summary cyc = cycEffects;
        final Set<String> drops = droppableCallees;
        final boolean collectingSink = candidateSink != null;

        List<Method> work = new ArrayList<Method>();
        for (Method method : program.getMethods().values()) {
            if (method.isUnsupported()) continue;   // not modelled — no ITS body / entry
            if (initLocals.get(method) == null) continue;
            work.add(method);
        }

        long tFrame = System.nanoTime();
        int threads = exportThreads();
        List<Fragment> fragments = new ArrayList<Fragment>(work.size());
        for (int i = 0; i < work.size(); i++) fragments.add(null);

        if (threads <= 1 || work.size() <= 1) {
            // Build order. Canonically the method iteration order; under
            // -Dbcterm.streamExport the callees-first order published by ReturnSummaries,
            // so a streamed pipeline can prove each method as soon as its own fragment
            // lands (its reachable closure only references callee fragments, which are
            // then already built). Only the BUILD sequence changes: each fragment is a
            // pure function of the shared BuildState (the parallel path already builds
            // in arbitrary order, A/B-validated byte-identical), and the merge below
            // still runs in canonical index order — the final ITS is byte-identical.
            int[] seq = buildSequence(work);
            // Streamed export (chantier (c)): when a sink is set (fork child), emit a
            // header, then each fragment the instant it is built — in the callees-first
            // build order, so the parent can prove each method as soon as its reachable
            // closure has arrived. The canonical merge below still runs (the child also
            // produces the authoritative whole-ITS payload), so nothing about the final
            // Result changes; streaming only front-runs the parent's proofs.
            StreamSink sink = streamSink;
            if (sink != null) {
                List<String> names = new ArrayList<String>(work.size());
                List<String> bases = new ArrayList<String>(work.size());
                for (Method m : work) { names.add(m.presentationName()); bases.add(m.functorBase()); }
                sink.emit(new StreamHeader(names, bases, frameLocals, frameStack));
            }
            boolean timeBuildMethod = Boolean.getBoolean("bcterm.timeBuildMethod");
            final int shId = shardId, shCount = shardCount;
            // K-process export (see ItsExportPipeline.shardedItsExport): a shard child
            // builds ONLY its assigned fragments, so its transient native Apron peak is
            // ~1/K and no single process OOMs at whole-jar scale. The partition is
            // cost-balanced (LPT), NOT round-robin — round-robin left one shard carrying
            // ~= the whole mono build. The header (full work list) is still emitted above;
            // each fragment carries its index, so the index-ordered merge is byte-identical.
            final int[] shardOf = (shCount > 1) ? buildShardAssignment(work, shCount) : null;
            // buildFragment allocates native Apron polyhedra that become garbage once the
            // fragment's integer ITS is produced (the streamed/merged Fragment.its carries only
            // plain integer constraints, no Abstract1). That native is freed by Apron's Cleaner
            // ONLY on a GC — but the export child runs with a small heap, so heap pressure fires
            // GC rarely while off-heap native grows unbounded, which is the measured whole-jar
            // OOM (~12.8 GB) even for a single builder. Pace an explicit GC every gcEveryUnits
            // fragments so the Cleaner reclaims the transient native and the footprint stays
            // bounded. Applies to ANY streamed build (K=1 stream child included), not just shards.
            final int gcEveryBuilt = Integer.getInteger("bcterm.gcEveryUnits", 0).intValue();
            int builtSinceGc = 0;
            // A shard child (shCount>1) streams every fragment over the socket and DISCARDS its
            // own returned Result (ItsExportPipeline.runShardChild) — the parent rebuilds/merges
            // from the stream. So once emitted the child needs the fragment no more: dropping it
            // from `fragments` (retained only for the local merge below) lets its native go too.
            // The K=1 stream child (runStreamChild) DOES use its returned merge, so it keeps them.
            // streamProbe (diagnostic, OFF) reads `fragments` after the loop, so keep them then.
            final boolean dropAfterEmit = shCount > 1 && sink != null
                    && !Boolean.getBoolean("bcterm.streamProbe");
            for (int j = 0; j < seq.length; j++) {
                int i = seq[j];
                if (shardOf != null && shardOf[i] != shId) continue;
                Fragment f = buildFragment(work.get(i), initLocals.get(work.get(i)).intValue(),
                        FL, FS, acyclic, ctxs, guar, res, program, cyc, retSums, drops, collectingSink);
                fragments.set(i, f);
                if (sink != null) sink.emit(new StreamedFragment(i, f));
                if (timeBuildMethod)   // per-fragment build cost probe (balance of process-parallel build)
                    System.err.printf("[buildMethod] %.1f ctx=%d %s%n",
                            f.plOwnNanos * 1e-6, f.ctxCount, work.get(i).presentationName());
                if (dropAfterEmit) fragments.set(i, null);
                if (gcEveryBuilt > 0 && ++builtSinceGc >= gcEveryBuilt) {
                    builtSinceGc = 0;
                    System.gc();
                }
            }
            if (Boolean.getBoolean("bcterm.streamProbe")) {
                // Feasibility probe support (in-process only). Availability must be
                // tracked per TRANSITION: addTransition registers endpoint locations
                // defensively, so a caller fragment "defines" a callee's entry location
                // without carrying its out-transitions. Also count duplicate-content
                // transitions across fragments — if the same transition is re-emitted
                // by several fragments, a byte-identical streamed subsystem needs every
                // copy, which changes the availability rule.
                java.util.IdentityHashMap<fr.univreunion.bcterm.its.ItsTransition, Integer> tpos =
                        new java.util.IdentityHashMap<fr.univreunion.bcterm.its.ItsTransition, Integer>();
                Map<String, Integer> pos = new LinkedHashMap<String, Integer>();
                Map<String, Integer> dupCount = new java.util.HashMap<String, Integer>();
                for (int j = 0; j < seq.length; j++) {
                    Fragment f = fragments.get(seq[j]);
                    pos.put(work.get(seq[j]).presentationName(), Integer.valueOf(j));
                    if (f == null || f.failed) continue;
                    for (fr.univreunion.bcterm.its.ItsTransition t : f.its.transitions()) {
                        tpos.put(t, Integer.valueOf(j));
                        Integer c = dupCount.get(t.toString());
                        dupCount.put(t.toString(), Integer.valueOf(c == null ? 1 : c + 1));
                    }
                }
                int dups = 0;
                for (Integer c : dupCount.values()) if (c.intValue() > 1) dups += c.intValue() - 1;
                System.err.println("[streamProbe] transitions total=" + tpos.size()
                        + " distinct-content=" + dupCount.size() + " duplicate-copies=" + dups);
                // Emitter uniqueness: does every source location get ALL its
                // out-transitions from a single fragment? Decides whether "the
                // emitting fragment arrived" is a well-defined completeness rule.
                Map<String, Set<Integer>> emitters = new java.util.HashMap<String, Set<Integer>>();
                for (int j = 0; j < seq.length; j++) {
                    Fragment f = fragments.get(seq[j]);
                    if (f == null || f.failed) continue;
                    for (fr.univreunion.bcterm.its.ItsTransition t : f.its.transitions())
                        emitters.computeIfAbsent(t.source().name(), s -> new java.util.HashSet<Integer>())
                                .add(Integer.valueOf(j));
                }
                int multi = 0;
                String multiSample = null;
                for (Map.Entry<String, Set<Integer>> en : emitters.entrySet()) {
                    if (en.getValue().size() > 1) { multi++; if (multiSample == null) multiSample = en.getKey(); }
                }
                System.err.println("[streamProbe] source-locations=" + emitters.size()
                        + " multi-emitter=" + multi + (multiSample == null ? "" : " sample=" + multiSample));
                // Completeness-rule probe: a streamed parent must decide from a location
                // NAME alone which fragment emits its out-transitions ("owner"). Names are
                // b_<functorBase>_<block><ctxSuffix>, so the candidate owner is the fragment
                // of <functorBase>. The rule is sound iff (i) every emitting location's
                // unique emitter IS its name's fragment — specialized __nc/__sj contexts
                // included, since each fragment builds all of its method's contexts — and
                // (ii) names resolving to no fragment (external stubs) never emit.
                final Map<String, Integer> baseToPos = new java.util.HashMap<String, Integer>();
                for (int j = 0; j < seq.length; j++)
                    baseToPos.put(work.get(seq[j]).functorBase(), Integer.valueOf(j));
                final java.util.regex.Pattern restPat =
                        java.util.regex.Pattern.compile("\\d+(?:__(?:nc|sj).*)?");
                java.util.function.Function<String, Integer> owner = name -> {
                    if (!name.startsWith("b_")) return null;
                    String n = name.substring(2);
                    Integer best = null;
                    int bestLen = -1;
                    for (int i = n.indexOf('_'); i >= 0; i = n.indexOf('_', i + 1)) {
                        Integer p = baseToPos.get(n.substring(0, i));
                        if (p != null && i > bestLen
                                && restPat.matcher(n.substring(i + 1)).matches()) {
                            best = p;
                            bestLen = i;
                        }
                    }
                    return best;
                };
                int srcMismatch = 0, srcUnresolved = 0;
                String misSample = null, unresSample = null;
                for (Map.Entry<String, Set<Integer>> en : emitters.entrySet()) {
                    Integer own = owner.apply(en.getKey());
                    if (own == null) {
                        srcUnresolved++;
                        if (unresSample == null) unresSample = en.getKey();
                    } else if (!en.getValue().contains(own)) {
                        srcMismatch++;
                        if (misSample == null) misSample = en.getKey();
                    }
                }
                System.err.println("[streamProbe] owner-rule: sources=" + emitters.size()
                        + " owner!=emitter=" + srcMismatch
                        + (misSample == null ? "" : " sample=" + misSample)
                        + " owner-unresolved=" + srcUnresolved
                        + (unresSample == null ? "" : " sample=" + unresSample));
                int refs = 0, crossDefault = 0, crossSpec = 0, leafResolved = 0, leafExternal = 0;
                String specSample = null;
                for (int j = 0; j < seq.length; j++) {
                    Fragment f = fragments.get(seq[j]);
                    if (f == null || f.failed) continue;
                    for (fr.univreunion.bcterm.its.ItsTransition t : f.its.transitions()) {
                        refs++;
                        String tn = t.target().name();
                        Set<Integer> em = emitters.get(tn);
                        if (em == null) {
                            if (owner.apply(tn) != null) leafResolved++; else leafExternal++;
                        } else if (!em.contains(Integer.valueOf(j))) {
                            if (tn.contains("__nc") || tn.contains("__sj")) {
                                crossSpec++;
                                if (specSample == null) specSample = tn;
                            } else {
                                crossDefault++;
                            }
                        }
                    }
                }
                System.err.println("[streamProbe] target-refs=" + refs
                        + " cross-fragment default=" + crossDefault
                        + " specialized=" + crossSpec
                        + (specSample == null ? "" : " specSample=" + specSample)
                        + " leaf-resolved=" + leafResolved
                        + " leaf-external=" + leafExternal);
                lastTxnPos = tpos;
                lastBuildPos = pos;
            }
        } else {
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(threads);
            try {
                List<java.util.concurrent.Future<Fragment>> futures =
                        new ArrayList<java.util.concurrent.Future<Fragment>>(work.size());
                for (final Method method : work) {
                    final int locals = initLocals.get(method).intValue();
                    futures.add(pool.submit(new java.util.concurrent.Callable<Fragment>() {
                        @Override public Fragment call() {
                            return buildFragment(method, locals, FL, FS, acyclic, ctxs, guar,
                                    res, program, cyc, retSums, drops, collectingSink);
                        }
                    }));
                }
                for (int i = 0; i < futures.size(); i++) {
                    try {
                        fragments.set(i, futures.get(i).get());
                    } catch (java.util.concurrent.ExecutionException ee) {
                        Throwable c = ee.getCause();
                        if (c instanceof RuntimeException) throw (RuntimeException) c;
                        if (c instanceof Error) throw (Error) c;
                        throw new RuntimeException(c);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException("ITS export interrupted", ie);
                    }
                }
            } finally {
                pool.shutdownNow();
            }
        }

        long tBuild = System.nanoTime();
        // Deterministic merge in method iteration order — reproduces the sequential
        // insertion order of every location and transition, hence byte-identical output.
        Map<String, String> methodByLocation = new LinkedHashMap<String, String>();
        Set<String> builtSpecEntries = new LinkedHashSet<String>();
        for (Fragment f : fragments) {
            if (f == null || f.failed) continue;
            for (fr.univreunion.bcterm.its.ItsLocation l : f.its.locations()) {
                its.addLocation(l);
                if (f.methodName != null) methodByLocation.put(l.name(), f.methodName);
            }
            for (fr.univreunion.bcterm.its.ItsTransition t : f.its.transitions()) its.addTransition(t);
            if (f.sink != null && candidateSink != null) candidateSink.addAll(f.sink);
            if (f.entryKey != null) entryByMethod.put(f.entryKey, f.entryFunctor);
            if (f.guaranteedKey != null) guaranteedEntryByMethod.put(f.guaranteedKey, f.guaranteedFunctor);
            builtSpecEntries.addAll(f.specEntries);
        }
        // The shared non-terminating sink a call to an unanalysable (unsupported)
        // in-program callee diverges into (audit S1 / A1). Harmless if unreferenced.
        PolyClpRelationBuilder.addDivergentSink(its, frameLocals, frameStack);

        // -Dbcterm.plAttribution (diagnostic): how much of the per-method fragment-PL time
        // is spent on ACYCLIC-TRIVIAL methods (entry cannot reach any control cycle in the
        // complete inter-procedural ITS — the reportAcyclicStats set) versus methods that
        // actually need a ranking proof. Gross ceiling for a fragment-pruning lever; the
        // truly-safe subset excludes acyclic methods whose body/summary feeds a caller's
        // cycle, which this location-level classification does NOT subtract.
        if (Boolean.getBoolean("bcterm.plAttribution")) {
            java.util.Set<String> reachesCycle = ItsReachability.locationsReachingCycle(its);
            // RaTI ranks each non-trivial method over its WHOLE (context-expanded) reachable
            // subgraph, so pruning callee f can change a verdict if f is FORWARD-reachable from
            // ANY location that reaches a cycle — every such location lies inside some non-trivial
            // method's ranking scope, across all call contexts. Seed = all of reachesCycle (not
            // just DEFAULT-context method entries, which miss the cross-context call edges);
            // forward-close over the full ITS. A location outside the closure is reachable only
            // from trivially-terminating computations and is byte-identically prunable BY
            // CONSTRUCTION.
            java.util.Map<String, java.util.List<String>> succ = new java.util.HashMap<String, java.util.List<String>>();
            for (ItsTransition t : its.transitions())
                succ.computeIfAbsent(t.source().name(), k -> new java.util.ArrayList<String>()).add(t.target().name());
            java.util.Set<String> consumedEntries = new java.util.HashSet<String>(reachesCycle);  // needed locations
            java.util.Deque<String> bfs = new java.util.ArrayDeque<String>(reachesCycle);
            while (!bfs.isEmpty()) {
                java.util.List<String> ss = succ.get(bfs.poll());
                if (ss == null) continue;
                for (String d : ss) if (consumedEntries.add(d)) bfs.add(d);
            }
            long cyclicNs = 0L, acyclicNs = 0L, safeNs = 0L, consumedNs = 0L;
            int cyclicN = 0, acyclicN = 0, safeN = 0, consumedN = 0;
            java.util.List<String> safeNames = new java.util.ArrayList<String>();
            for (Fragment f : fragments) {
                if (f == null || f.failed) continue;
                boolean reachesCyc = f.entryFunctor != null && reachesCycle.contains(f.entryFunctor);
                if (reachesCyc) { cyclicNs += f.plOwnNanos; cyclicN++; continue; }
                acyclicNs += f.plOwnNanos; acyclicN++;
                boolean consumed = f.entryFunctor != null && consumedEntries.contains(f.entryFunctor);
                if (consumed) { consumedNs += f.plOwnNanos; consumedN++; }
                else { safeNs += f.plOwnNanos; safeN++; if (f.entryKey != null) safeNames.add(f.entryKey); }
            }
            double ms = 1e-6;
            long totNs = cyclicNs + acyclicNs;
            System.err.printf("[plAttribution] fragment-PL=%.0fms | cyclic(needed)=%.0fms (%d) "
                    + "| acyclic-trivial=%.0fms (%d, %.1f%% of fragment-PL) "
                    + "| globalSummaries(unattributed)=%.0fms reused=%b%n",
                    totNs * ms, cyclicNs * ms, cyclicN, acyclicNs * ms, acyclicN,
                    totNs <= 0 ? 0.0 : 100.0 * acyclicNs / totNs, lastGlobalPlMs, !freshState);
            System.err.printf("[plAttribution] refined: SAFE-skip(acyclic & not-reachable-from-cycle)=%.0fms (%d) "
                    + "| consumed-by-cycle(must keep)=%.0fms (%d) | safe%%ofFragmentPL=%.1f%%%n",
                    safeNs * ms, safeN, consumedNs * ms, consumedN,
                    totNs <= 0 ? 0.0 : 100.0 * safeNs / totNs);
            String dump = System.getProperty("bcterm.dumpSafeSkip");
            if (dump != null && !dump.isEmpty()) {
                try {
                    java.nio.file.Files.write(java.nio.file.Paths.get(dump), safeNames);
                    System.err.println("[plAttribution] wrote " + safeN + " safe-skip names to " + dump);
                } catch (java.io.IOException e) {
                    System.err.println("[plAttribution] WARNING: cannot write safe-skip dump: " + e.getMessage());
                }
            }
        }
        long tEnd = System.nanoTime();
        if (TIME) {
            double ms = 1e-6;
            System.err.printf(
                "[timeExport] threads=%d methods=%d | cycEffects=%.0f contexts=%.0f guaranteed=%.0f "
                + "returnSummaries=%.0f frames=%.0f | buildLoop=%.0f (PA=%.0f PL=%.0f work) merge=%.0f "
                + "| TOTAL=%.0f ms reused=%b%n",
                threads, work.size(),
                freshState ? st.msCyc : 0.0, freshState ? st.msCtx : 0.0, freshState ? st.msGuar : 0.0,
                freshState ? st.msSum : 0.0, freshState ? st.msFrame : 0.0,
                (tBuild - tFrame) * ms, paLocalMillis(), plLocalMillis(), (tEnd - tBuild) * ms,
                (freshState ? (st.msCyc + st.msCtx + st.msGuar + st.msSum + st.msFrame) : 0.0)
                        + (tEnd - tFrame) * ms, !freshState);
        }
        Result r = new Result(its, entryByMethod, guaranteedEntryByMethod);
        r.methodByLocation = methodByLocation;
        r.builtSpecEntries = builtSpecEntries;
        if (Boolean.getBoolean("bcterm.auditAcyclicWins")) {
            // Whole-ITS dangling census (audit): context-specialised METHOD-ENTRY
            // locations (defaultEntry + "__…", the exact tier-3 probe shape) that no
            // fragment built — each one both hides its method's cycles from every caller
            // that descends into it and hands the acyclic-inputs tier an empty,
            // vacuously provable sub-system.
            java.util.List<String> prefixes = new java.util.ArrayList<String>();
            for (String e : entryByMethod.values()) prefixes.add(e + "__");
            int dangling = 0;
            StringBuilder sample = new StringBuilder();
            for (fr.univreunion.bcterm.its.ItsLocation l : its.locations()) {
                String nm = l.name();
                if (builtSpecEntries.contains(nm)) continue;
                for (String p : prefixes) {
                    if (nm.startsWith(p)) {
                        if (dangling++ < 5) sample.append(' ').append(nm);
                        break;
                    }
                }
            }
            System.err.println("[auditAcyclic] danglingEntries=" + dangling
                    + " builtSpecEntries=" + builtSpecEntries.size()
                    + (dangling > 0 ? " sample:" + sample : ""));
        }
        r.state = st;
        return r;
    }

    /**
     * Worker count for the per-method ITS build. Defaults to 1 (sequential): the
     * multi-threaded path is byte-identical but the shared Apron layer crashes at
     * whole-jar scale (see the export header), so parallelism is opt-in via
     * {@code -Dbcterm.exportThreads=N} for experimentation only.
     */
    private static int exportThreads() {
        String p = System.getProperty("bcterm.exportThreads");
        if (p != null) {
            try { return Integer.parseInt(p.trim()); } catch (NumberFormatException ignore) {}
        }
        return 1;
    }

    /** streamProbe support (in-process export only): transition (identity) → build
     *  position of its emitting fragment, and method presentationName → build position. */
    private static volatile java.util.IdentityHashMap<fr.univreunion.bcterm.its.ItsTransition, Integer> lastTxnPos =
            new java.util.IdentityHashMap<fr.univreunion.bcterm.its.ItsTransition, Integer>();
    private static volatile Map<String, Integer> lastBuildPos = Collections.emptyMap();
    public static java.util.IdentityHashMap<fr.univreunion.bcterm.its.ItsTransition, Integer> lastTxnPos() { return lastTxnPos; }
    public static Map<String, Integer> lastBuildPos() { return lastBuildPos; }

    /**
     * The fragment build sequence over {@code work} indices: identity by default;
     * under {@code -Dbcterm.streamExport}, ReturnSummaries' callees-first method order
     * (methods it does not cover — e.g. no analysable unit — keep their canonical
     * relative order at the end).
     */
    private static int[] buildSequence(List<Method> work) {
        int[] seq = new int[work.size()];
        if (!Boolean.getBoolean("bcterm.streamExport")) {
            for (int i = 0; i < seq.length; i++) seq[i] = i;
            return seq;
        }
        Map<String, Integer> idx = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < work.size(); i++) idx.put(work.get(i).presentationName(), Integer.valueOf(i));
        boolean[] placed = new boolean[work.size()];
        int k = 0;
        for (String name : ReturnSummaries.lastSeedMethodOrder()) {
            Integer i = idx.get(name);
            if (i != null && !placed[i.intValue()]) { placed[i.intValue()] = true; seq[k++] = i.intValue(); }
        }
        for (int i = 0; i < work.size(); i++) if (!placed[i]) seq[k++] = i;
        return seq;
    }

    /**
     * K-process build partition, balanced by estimated per-fragment cost.
     * Round-robin {@code i % K} clusters expensive methods into one shard
     * (measured on the whole jar: one shard's wall ~= the whole mono build,
     * so the process-parallel wall was ~unchanged). Instead assign fragments
     * to shards greedily in descending-cost order (LPT bin-packing), so the
     * peak shard load ~= total/K. Cost proxy = bytecode instruction count
     * (known before build, deterministic). Computed identically in every shard
     * child (pure function of {@code work} and {@code k}); each child keeps only
     * indices assigned to its id, and the parent's index-ordered merge stays
     * byte-identical to a single build.
     */
    static int[] buildShardAssignment(List<Method> work, int k) {
        int n = work.size();
        final long[] cost = new long[n];
        for (int i = 0; i < n; i++) cost[i] = methodBuildCost(work.get(i));
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = Integer.valueOf(i);
        java.util.Arrays.sort(order, (a, b) -> {
            if (cost[a.intValue()] != cost[b.intValue()])
                return cost[a.intValue()] > cost[b.intValue()] ? -1 : 1;
            return a.intValue() - b.intValue();   // stable tie-break by index
        });
        int[] shardOf = new int[n];
        long[] load = new long[k];
        for (Integer oi : order) {
            int i = oi.intValue();
            int best = 0;
            for (int s = 1; s < k; s++) if (load[s] < load[best]) best = s;
            shardOf[i] = best;
            load[best] += cost[i];
        }
        return shardOf;
    }

    /** A-priori build-cost proxy for a method: total bytecode instruction count
     *  ({@code +1} so a bodyless method still occupies a slot). */
    private static long methodBuildCost(Method m) {
        long instrs = 0L;
        for (BasicBlock b : m.getCfg().getBlocks()) instrs += b.getInstructions().size();
        return instrs + 1L;
    }

    // =========================================================================
    // Streamed export (chantier (c) overlap): child-side protocol messages and
    // parent-side canonical merge. The child emits one StreamHeader, then one
    // StreamedFragment per method IN BUILD ORDER (bottom-up under
    // -Dbcterm.streamExport), then the final ExportPayload; the parent replays
    // arrived fragments at their canonical index with the SAME merge loop as
    // buildFrom, so any sub-system whose reachable closure only spans arrived
    // fragments is extracted byte-identically to the final ITS (transition
    // partition + unique-emitter + owner-by-name invariants).
    // =========================================================================

    /** Consumer of the child-side streamed-export messages (see ItsExportPipeline). */
    public interface StreamSink { void emit(java.io.Serializable msg); }

    /** Set (child-side only) before {@link #export} to stream fragments as they build;
     *  ignored by the parallel build path (streaming requires the sequential loop). */
    public static void setStreamSink(StreamSink s) { streamSink = s; }
    private static volatile StreamSink streamSink;

    /** K-process export shard selector: the sequential build loop builds only the fragments
     *  assigned to shard {@code id} by the cost-balanced (LPT) partition over {@code count}
     *  shards (see {@link #buildShardAssignment}) — NOT a round-robin {@code i % count == id}
     *  residue, which left one shard carrying ~= the whole mono build. {@code count=1}
     *  (default) builds every fragment. Set (child-side) before {@link #export}; reset to
     *  {@code (0,1)} after. See {@link ItsExportPipeline#shardedItsExport}. */
    public static void setExportShard(int id, int count) { shardId = id; shardCount = count; }
    private static volatile int shardId = 0, shardCount = 1;

    /** 3-process pre-pass: the finalised return-summary table shipped from the summary process
     *  P1. Set (child-side) before {@link #export} so this builder injects it via
     *  {@link #computeStateWithSummaries} instead of running the ~3–4 GB fixpoint; {@code null}
     *  (default) computes summaries locally. See {@link ItsExportPipeline}. */
    public static void setInjectedSummaries(
            Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> s) {
        injectedSummaries = s;
    }
    private static volatile Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron>
            injectedSummaries;

    /** Snapshots a return-summary table into its process-portable wire form (see
     *  {@link fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm}). */
    public static java.util.HashMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm>
            serializeSummaries(
                    Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> table) {
        java.util.HashMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm> out =
                new java.util.HashMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm>(
                        table.size() * 2);
        for (Map.Entry<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> e : table.entrySet())
            out.put(e.getKey(), e.getValue().toSerial());
        return out;
    }

    /** Rebuilds a return-summary table from its wire form (native backing reconstructed exactly).
     *  EAGER: materialises every summary. Prefer {@link #lazySummaries} on a fragment builder — it
     *  reconstructs only the summaries the build actually reads, so K shards do not each duplicate
     *  the whole native summary table (the measured shard-phase memory wall). */
    public static java.util.LinkedHashMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron>
            deserializeSummaries(
                    Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm> ser) {
        java.util.LinkedHashMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> out =
                new java.util.LinkedHashMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron>(
                        ser.size() * 2);
        for (Map.Entry<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm> e : ser.entrySet())
            out.put(e.getKey(), fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.fromSerial(e.getValue()));
        return out;
    }

    /** A lazily-materialising view of a shipped summary table: {@link #get} rebuilds the native
     *  polyhedron the first time a functor is read and caches it; every other functor stays as
     *  Apron-free wire data. The build reads the table only by {@code get(functor)} at composed
     *  call sites (PolyCallComposition), so a fragment builder P2 materialises just the callee
     *  summaries its own fragments reference — bounding each shard's native summary footprint to
     *  its callee set instead of the whole program's table. */
    public static Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> lazySummaries(
            Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm> ser) {
        return new LazySummaryTable(ser);
    }

    private static final class LazySummaryTable
            extends java.util.AbstractMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> {
        private final Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm> ser;
        // Bounded LRU (access-order): the materialised native polyhedra are the dominant unbounded
        // native holder in a whole-jar P2 build — reconstructing every touched summary rebuilds most
        // of the ~3-4 GB native table and never releases it (measured: the residual monotonic native
        // climb after unchangedMemo is capped). Cap the count and let the eldest fall out; an evicted
        // entry is NOT disposed (a concurrent composition may still hold it) but becomes unreferenced
        // and is reclaimed by Apron's Cleaner at the next paced GC (bcterm.gcEveryUnits). A later
        // re-read misses and re-materialises via fromSerial (deterministic → byte-id). Synchronised:
        // the in-process parallel build path can call get() from several worker threads.
        private final int cap = Integer.getInteger("bcterm.summaryCacheMax", 2048).intValue();
        private final java.util.LinkedHashMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> cache;
        LazySummaryTable(Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm> ser) {
            this.ser = ser;
            this.cache = new java.util.LinkedHashMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron>(
                    Math.max(16, Math.min(cap, ser.size()) * 4 / 3 + 1), 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        Map.Entry<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> e) {
                    return cap > 0 && size() > cap;   // drop reference; Cleaner frees native on GC
                }
            };
        }
        @Override public synchronized fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron get(Object key) {
            fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron p = cache.get(key);
            if (p != null) return p;
            fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm f = ser.get(key);
            if (f == null) return null;
            p = fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.fromSerial(f);
            cache.put((String) key, p);
            return p;
        }
        @Override public boolean containsKey(Object key) { return ser.containsKey(key); }
        @Override public int size() { return ser.size(); }
        /** Correctness fallback only — the build path never iterates the table (get-only). If some
         *  path does, materialise eagerly rather than silently drop entries. */
        @Override public Set<Entry<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron>> entrySet() {
            java.util.LinkedHashMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> all =
                    new java.util.LinkedHashMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron>();
            for (String k : ser.keySet()) all.put(k, get(k));
            return all.entrySet();
        }
    }

    /** First streamed message: the canonical work list and the global frame sizes —
     *  everything the parent needs to place fragments, resolve location owners by
     *  name, and append the shared divergent sink. */
    public static final class StreamHeader implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        /** presentationName of each fragment-bearing method, canonical index order. */
        public final List<String> workNames;
        /** functorBase of each work method, same order (location-owner resolution). */
        public final List<String> workBases;
        public final int frameLocals, frameStack;
        StreamHeader(List<String> workNames, List<String> workBases, int frameLocals, int frameStack) {
            this.workNames = workNames;
            this.workBases = workBases;
            this.frameLocals = frameLocals;
            this.frameStack = frameStack;
        }
    }

    /** One method's fragment, streamed right after it is built. */
    public static final class StreamedFragment implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        /** Canonical work index (NOT build position — fragments arrive out of index order). */
        public final int index;
        public final String methodName;
        /** True when the method's analysis failed mid-build: the merge skips it and the
         *  method is unsupported (the ITS below is null). */
        public final boolean failed;
        public final IntegerTransitionSystem its;
        public final String entryKey, entryFunctor, guaranteedKey, guaranteedFunctor;
        public final List<String> specEntries;
        StreamedFragment(int index, Fragment f) {
            this.index = index;
            this.methodName = f.methodName;
            this.failed = f.failed;
            this.its = f.failed ? null : f.its;
            this.entryKey = f.entryKey;
            this.entryFunctor = f.entryFunctor;
            this.guaranteedKey = f.guaranteedKey;
            this.guaranteedFunctor = f.guaranteedFunctor;
            this.specEntries = new ArrayList<String>(f.specEntries);
        }
    }

    /**
     * Parent-side canonical merge of the fragments arrived so far ({@code null} = not
     * arrived): the exact {@link #buildFrom} merge loop (locations and transitions
     * replayed at their canonical index, divergent sink appended last), so location
     * first-registration order and transition order match the final ITS restricted to
     * the arrived fragments. No {@code state} and no numeric entries: the authoritative
     * EOF payload replaces this partial Result once the stream completes.
     */
    public static Result mergeStreamed(StreamHeader header, StreamedFragment[] byIndex) {
        IntegerTransitionSystem its = new IntegerTransitionSystem("program", "");
        Map<String, String> entryByMethod = new LinkedHashMap<String, String>();
        Map<String, String> guaranteedEntryByMethod = new LinkedHashMap<String, String>();
        Map<String, String> methodByLocation = new LinkedHashMap<String, String>();
        Set<String> builtSpecEntries = new LinkedHashSet<String>();
        for (StreamedFragment f : byIndex) {
            if (f == null || f.failed) continue;
            for (fr.univreunion.bcterm.its.ItsLocation l : f.its.locations()) {
                its.addLocation(l);
                if (f.methodName != null) methodByLocation.put(l.name(), f.methodName);
            }
            for (fr.univreunion.bcterm.its.ItsTransition t : f.its.transitions()) its.addTransition(t);
            if (f.entryKey != null) entryByMethod.put(f.entryKey, f.entryFunctor);
            if (f.guaranteedKey != null) guaranteedEntryByMethod.put(f.guaranteedKey, f.guaranteedFunctor);
            builtSpecEntries.addAll(f.specEntries);
        }
        PolyClpRelationBuilder.addDivergentSink(its, header.frameLocals, header.frameStack);
        Result r = new Result(its, entryByMethod, guaranteedEntryByMethod);
        r.methodByLocation = methodByLocation;
        r.builtSpecEntries = builtSpecEntries;
        return r;
    }

    /** A single method's ITS contribution, built off the shared system for a later ordered merge. */
    private static final class Fragment {
        final IntegerTransitionSystem its = new IntegerTransitionSystem("program", "");
        final Set<String> sink;
        final Set<String> specEntries = new LinkedHashSet<String>();
        boolean failed;
        String entryKey, entryFunctor, guaranteedKey, guaranteedFunctor;
        String methodName;   // owning method presentationName (for methodByLocation)
        long plOwnNanos;     // -Dbcterm.plAttribution: this method's own PL fragment time
        int ctxCount;        // -Dbcterm.timeBuildMethod: contexts rebuilt for this fragment
        Fragment(boolean collectingSink) {
            this.sink = collectingSink ? new LinkedHashSet<String>() : null;
        }
    }

    /** Builds one method's transitions (every context) into a private fragment ITS. */
    private static Fragment buildFragment(Method method, int locals, int frameLocals, int frameStack,
            boolean acyclicHeap, Map<Method, Set<ClpPlContext>> contexts,
            Map<Method, ClpPlContext> guaranteed, ClpPlRelationBuilder.CallTargetResolver resolver,
            Program program, CyclicityEffects.Summary cycEffects,
            Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron> returnSummaries,
            Set<String> droppableCallees, boolean collectingSink) {
        Fragment frag = new Fragment(collectingSink);
        frag.methodName = method.presentationName();
        List<ClpPlContext> ordered = new ArrayList<ClpPlContext>(contexts.get(method));
        Collections.sort(ordered);
        frag.ctxCount = ordered.size();
        // Safe-skip (acyclic-fragment pruning): the method's fragment is emitted as a
        // SKELETON — same locations/edges/callee-entry names in the same order, empty
        // guards, havoc updates, zero Apron compose (see PolyItsEmitter#addMethodToIts's
        // skeleton contract for the byte-identity argument).
        boolean skeleton = skipFragmentSet().contains(method.presentationName());
        try {
            for (ClpPlContext ctx : ordered) {
                long _tPa = System.nanoTime();
                BytecodeSharingAnalysis.Result sharing =
                        SharingCyclicityMemo.sharing(method, locals, ctx, cycEffects);
                Set<Integer> ncInputs = ctx.nonCyclicInputs();
                if (acyclicHeap) {
                    ncInputs = new LinkedHashSet<Integer>(ncInputs);
                    ncInputs.addAll(ClpPlExporter.referenceInputLocals(method));
                }
                BytecodeCyclicityAnalysis.Result cyclicity =
                        SharingCyclicityMemo.cyclicity(method, locals, ctx, ncInputs, sharing, cycEffects);
                BytecodeAliasingAnalysis.Result aliasing =
                        SharingCyclicityMemo.aliasing(method, locals, cycEffects);
                BytecodeTypeAnalysis.Result typing =
                        SharingCyclicityMemo.typing(method, locals, cycEffects);
                paNanos.add(System.nanoTime() - _tPa);

                long _tPl = System.nanoTime();
                PolyClpRelationBuilder.addMethodToIts(frag.its, method, locals, frameLocals, frameStack,
                        cyclicity, sharing, aliasing, typing, ctx, resolver, program,
                        cycEffects, returnSummaries, droppableCallees, frag.sink, skeleton);
                long _dPl = System.nanoTime() - _tPl;
                plNanos.add(_dPl);
                frag.plOwnNanos += _dPl;
            }
        } catch (RuntimeException ex) {
            // Second-line fail-safe (see ClpPlExporter): a body the opcode check
            // failed to flag. Skip its entry registration; orphan transitions are
            // unreachable from any start functor and thus harmless.
            method.markUnsupported("analysis failed (" + ex.getClass().getSimpleName()
                    + (ex.getMessage() != null ? ": " + ex.getMessage() : "") + ")");
            frag.failed = true;
            return frag;
        }

        BasicBlock entry = entryBlock(method);
        if (entry != null) {
            // Context-specialised entry functors whose fragment was actually BUILT above —
            // as opposed to a location that exists only as a caller's descent-edge target
            // (see RankingCascade.proveAcyclicRankingWhich: probing such a dangling entry
            // proves an EMPTY sub-system). Consumed by the acyclic-tier audit/guard.
            for (ClpPlContext ctx : ordered) {
                if (!ClpPlContext.DEFAULT.equals(ctx)) {
                    frag.specEntries.add(ClpPlRelationBuilder.blockFunctor(
                            method.functorBase(), entry, ctx));
                }
            }
            frag.entryKey = method.presentationName();
            frag.entryFunctor = ClpPlRelationBuilder.blockFunctor(
                    method.functorBase(), entry, ClpPlContext.DEFAULT);
            ClpPlContext g = guaranteed.get(method);
            if (g != null) {
                frag.guaranteedKey = method.presentationName();
                frag.guaranteedFunctor = ClpPlRelationBuilder.blockFunctor(
                        method.functorBase(), entry, g);
            }
        }
        return frag;
    }

    private static BasicBlock entryBlock(Method method) {
        if (method.getStartBlock() != null) return method.getStartBlock();
        List<BasicBlock> blocks = method.getCfg().getBlocks();
        return blocks.isEmpty() ? null : blocks.get(0);
    }

    // =========================================================================
    // Plan A — closed-world numeric preconditions
    // =========================================================================

    /** A method's numeric closed-world entry: the synthetic start functor whose guard
     *  restricts entry to the call-site path-length precondition, with the constraints also
     *  kept in {@code LI*} text form for the report. */
    public static final class NumericEntry implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        /** Synthetic ITS start functor ({@code koat_numinit_<base>}) carrying the guard. */
        public final String functor;
        /** The exact call-site hull rendered over input locals, e.g. {@code ["LI1 >= 0"]} — the
         *  precise (possibly multi-variable affine) precondition the guard enforces. */
        public final List<String> liConstraints;
        /** The per-variable bounding box of the same hull ({@code ["LI2 - 1 >= 0", …]}), a
         *  strictly weaker (larger) region that reads one bound per input. Sound as a "bounded
         *  by callers" display (box ⊇ hull); preferred by the report for its exploitability, with
         *  {@link #liConstraints} the exact fallback. Empty when the box adds nothing. */
        public final List<String> boxConstraints;
        NumericEntry(String functor, List<String> liConstraints, List<String> boxConstraints) {
            this.functor = functor;
            // Defensive copies guarantee a serialisable list implementation: the entry
            // crosses the export-fork boundary inside the serialised Result.
            this.liConstraints = new ArrayList<String>(liConstraints);
            this.boxConstraints = new ArrayList<String>(boxConstraints);
        }
    }

    /**
     * Attaches per-method closed-world <em>numeric</em> preconditions (Plan A) to {@code r}'s
     * ITS. For each method whose in-program call sites impose a non-trivial path-length
     * precondition on its input locals (the convex hull over the sites, see
     * {@link NumericCallContexts}), this adds a synthetic start location
     * <pre>{@code koat_numinit_<base>(args) -> <entry>(args) :|: <precondition over LI*>}</pre>
     * and returns {@code presentationName -> }{@link NumericEntry}. The new location has NO
     * other in-edge, so every pre-existing start functor's reachable sub-system — hence every
     * open-world / guaranteed proof and complexity bound — stays byte-identical; only a fresh,
     * separately-rooted guarded entry is added. The guarded body is the method's guaranteed
     * (structural closed-world) sub-system when it has one, else its default sub-system.
     *
     * <p>Requires the transient {@link Result#state} (in-process build or the export-fork
     * CHILD); on a state-less deserialised Result it returns whatever the child attached
     * (the serialised {@link Result#numericEntries} cache) or empty. Invoked lazily by the
     * default verdict path (first still-UNKNOWN method), by the report path, and eagerly by
     * the fork child before serialisation.
     */
    public static Map<String, NumericEntry> attachNumericPreconditions(Result r) {
        if (r.numericEntries != null) return r.numericEntries;
        BuildState st = r.state;
        if (st == null) return Collections.emptyMap();
        Map<Method, PLPolyhedron> pre = NumericCallContexts.compute(
                st.program, st.initLocals, st.cycEffects, st.resolver, st.returnSummaries,
                tierRelevantMethods(r, st));
        Map<String, NumericEntry> out = new LinkedHashMap<String, NumericEntry>();
        for (Map.Entry<Method, PLPolyhedron> e : pre.entrySet()) {
            Method m = e.getKey();
            PLPolyhedron poly = e.getValue();
            try {
                String name = m.presentationName();
                String entryFunctor = r.guaranteedEntryByMethod.get(name);
                if (entryFunctor == null) entryFunctor = r.entryByMethod.get(name);
                ItsLocation entryLoc = entryFunctor == null ? null : r.its.location(entryFunctor);
                if (entryLoc == null) continue;
                List<ItsLinearConstraint> guard = ItsConstraints.extract(
                        poly, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
                if (guard.isEmpty()) continue;   // ⊤ over the inputs: nothing to restrict
                List<String> liForm = PolyToClp.constraints(
                        poly, ItsVars.IN_LOC, ItsVars.IN_STK, ItsVars.OUT_LOC, ItsVars.OUT_STK);
                // The per-input box of the same hull, computed while the polyhedron is live —
                // an exploitable one-bound-per-variable rendering for the report (box ⊇ hull, so
                // sound as a "bounded by callers" precondition).
                List<String> boxForm = poly.inputBox();
                String functor = "koat_numinit_" + m.functorBase();
                ItsLocation numinit = new ItsLocation(functor, headArgs(st.frameLocals, st.frameStack));
                r.its.addLocation(numinit);
                r.its.addTransition(new ItsTransition(numinit, entryLoc, guard,
                        identityUpdates(st.frameLocals, st.frameStack)));
                // Attribute the synthetic location to its method so the bottom-up call order
                // (which keys off methodByLocation) treats it as an extra entry, not a foreign
                // location. Defensive against an immutable map on a non-buildFrom Result.
                try { r.methodByLocation.put(functor, name); } catch (UnsupportedOperationException ignore) {}
                out.put(name, new NumericEntry(functor, liForm, boxForm));
            } finally {
                poly.dispose();
            }
        }
        r.numericEntries = out;
        return out;
    }

    /**
     * The methods whose numeric closed-world tier could ever fire: those whose (guaranteed,
     * else default) entry can reach a CYCLE in the ITS — an unsupported transition counts as
     * one, conservatively. A method whose reachable sub-system is an acyclic, fully-supported
     * graph is proved TERMINATES by the plain ranking tier unconditionally, so its numeric
     * entry would never be consulted; skipping its call-site hull is verdict- and
     * report-neutral and spares {@link NumericCallContexts} a per-caller path-length pass
     * that dominated the attach cost at whole-jar scale.
     *
     * <p>Structural, not tuned: "reaches a cycle" is computed by iteratively peeling
     * effectively-sink locations (out-degree 0 once removed successors are discounted); the
     * survivors are exactly the locations with an infinite path, i.e. those reaching a cycle.
     */
    private static Set<Method> tierRelevantMethods(Result r, BuildState st) {
        Map<String, Integer> outDeg = new LinkedHashMap<String, Integer>();
        Map<String, List<String>> preds = new LinkedHashMap<String, List<String>>();
        for (ItsLocation l : r.its.locations()) outDeg.put(l.name(), Integer.valueOf(0));
        for (ItsTransition t : r.its.transitions()) {
            String src = t.source().name();
            outDeg.put(src, Integer.valueOf(outDeg.get(src).intValue() + 1));
            if (t.isSupported()) {
                List<String> p = preds.get(t.target().name());
                if (p == null) preds.put(t.target().name(), p = new ArrayList<String>());
                p.add(src);
            }
            // An unsupported transition's out-degree contribution is never discounted
            // (no preds entry), pinning its source — and everything reaching it — as
            // a survivor: over-approximated behaviour must stay tier-relevant.
        }
        java.util.ArrayDeque<String> sinks = new java.util.ArrayDeque<String>();
        for (Map.Entry<String, Integer> e : outDeg.entrySet()) {
            if (e.getValue().intValue() == 0) sinks.add(e.getKey());
        }
        while (!sinks.isEmpty()) {
            List<String> p = preds.get(sinks.poll());
            if (p == null) continue;
            for (String q : p) {
                int d = outDeg.get(q).intValue() - 1;
                outDeg.put(q, Integer.valueOf(d));
                if (d == 0) sinks.add(q);
            }
        }
        Set<Method> wanted = new LinkedHashSet<Method>();
        for (Method m : st.program.getMethods().values()) {
            String name = m.presentationName();
            String entry = r.guaranteedEntryByMethod.get(name);
            if (entry == null) entry = r.entryByMethod.get(name);
            Integer d = entry == null ? null : outDeg.get(entry);
            if (d != null && d.intValue() > 0) wanted.add(m);
        }
        return wanted;
    }

    /** {@code [LI0…LI_{n-1}, SI0…SI_{m-1}]} — the uniform head argument names. */
    private static List<String> headArgs(int n, int m) {
        List<String> a = new ArrayList<String>();
        for (int i = 0; i < n; i++) a.add(ItsVars.IN_LOC + i);
        for (int i = 0; i < m; i++) a.add(ItsVars.IN_STK + i);
        return a;
    }

    /** Identity updates: pass the input state through unchanged to the guarded entry. */
    private static List<ItsLinearExpression> identityUpdates(int n, int m) {
        List<ItsLinearExpression> u = new ArrayList<ItsLinearExpression>();
        for (int i = 0; i < n; i++) u.add(ItsLinearExpression.variable(ItsVars.IN_LOC + i));
        for (int i = 0; i < m; i++) u.add(ItsLinearExpression.variable(ItsVars.IN_STK + i));
        return u;
    }
}
