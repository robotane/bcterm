package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import fr.univreunion.bcterm.clp.BottomUpCallOrder;
import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.its.ItsReachability;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.ComplexityResult;
import fr.univreunion.bcterm.solver.IRankFinderProver;
import fr.univreunion.bcterm.solver.KoatProver;
import fr.univreunion.bcterm.solver.NegativeRecursionGuard;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationReport;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * The per-method verdict phase, extracted from {@link Main} (SMELL-01): the T0
 * acyclic-skip, the backend dispatch (cTI / iRankFinder / RaTI cascade / portfolio),
 * the Plan A closed-world numeric tier, the verdict lines, the grouped-report fact
 * collection and the bottom-up summary cut. One instance per run: the constructor
 * builds the pre-loop scaffolding (skip sets, report state), {@link #run} proves
 * every method, {@link #printReport} renders the grouped report afterwards.
 */
final class VerdictLoop {

    private final Program program;
    private final ItsExporter.Result its;
    private final File plFile;
    private final Main.Backend backend;
    private final BinTermProver cti;
    private final IRankFinderProver irf;
    private final RatiProver rati;
    private final boolean irfAvailable;
    private final boolean bottomUp;
    /** Verdicts proved DURING the export by the streamed-overlap prover (null when no overlap
     *  ran): a method present here skips the RaTI cascade — its outcome was already computed
     *  against a byte-identical partial ITS — while the verdict line, report fact and bottom-up
     *  cut are produced by the same code as a fresh proof. */
    private final Map<String, RankingCascade.CascadeOutcome> streamMemo;

    private final boolean acyclicSkip;
    private final Set<String> reachesCycle;
    /** Whether the grouped report ({@code -Dbcterm.report}) is live for this run. */
    final boolean report;
    private final java.util.List<ReportAssembler.ReportFact> reportFacts;
    private final Set<String> cycleOwnerBases;
    private final KoatProver reportKoat;
    /** Whether the closed-world numeric tier runs on the DEFAULT verdict path (RaTI ranks
     *  the guarded entry, no KoAT needed). Kill-switch {@code -Dbcterm.numericClosedWorld=false}. */
    private final boolean numericTier;
    /** Lazily attached ({@link #numericEntries()}): non-null once computed. */
    private Map<String, ItsExporter.NumericEntry> numericByMethod;

    // Verdict-phase state, assigned at the top of run() (counted in the verdict-loop
    // phase timing, exactly as when this lived inline in main()).
    private boolean rankParallelEnabled;
    private int methodBudget;
    private ExecutorService cascadePool;
    private java.util.Set<String> cutEntries;
    private BottomUpCallOrder order;

    /** Whether any method matched the filter (drives main's "No methods matched" exit). */
    boolean anyResult;

    VerdictLoop(Program program, ItsExporter.Result its, File plFile, Main.Backend backend,
            boolean complexity, boolean bottomUp, BinTermProver cti, IRankFinderProver irf,
            RatiProver rati, boolean irfAvailable,
            Map<String, RankingCascade.CascadeOutcome> streamMemo) {
        this.program = program;
        this.its = its;
        this.plFile = plFile;
        this.backend = backend;
        this.streamMemo = streamMemo;
        // The pure-CTI path proves from the CLP(PL) program alone and builds no ITS
        // (its == null) — every ITS-derived optimisation below must then stand down.
        this.bottomUp = bottomUp && its != null;
        this.cti = cti;
        this.irf = irf;
        this.rati = rati;
        this.irfAvailable = irfAvailable;

        // T0 acyclic-skip: a method whose ITS-reachable subgraph is a finite DAG (no
        // back-edge, no call/divergent edge into a cycle, no unmodelled step) terminates
        // for ALL inputs — a finite DAG has no infinite run whatever the heap. We then
        // report TERMINATES with zero LP and zero RaTI subprocess. Sound (the ITS
        // over-approximates runs; an unsupported transition keeps its source "cyclic"),
        // and verdict-faithful to what RaTI returns on an acyclic system ("no non-trivial
        // SCC — trivially terminating"). Computed once over the whole inter-procedural
        // graph. Kill-switch -Dbcterm.acyclicSkip=false restores the spawn-everything path
        // for A/B verification.
        this.acyclicSkip = its != null
                && !"false".equals(System.getProperty("bcterm.acyclicSkip"));
        this.reachesCycle = acyclicSkip
                ? ItsReachability.locationsReachingCycle(its.its)
                : java.util.Collections.<String>emptySet();

        // Grouped end-of-run termination report (-Dbcterm.report=true): an opt-in, generic
        // presentation of the same per-method verdicts, sorted into the four ProofKind
        // buckets. Accumulated as the verdict loop runs; printed after it. The per-method
        // [BCTerm] lines are untouched, so nothing the gate scripts parse changes.
        this.report = Boolean.getBoolean("bcterm.report");
        this.reportFacts = report ? new java.util.ArrayList<ReportAssembler.ReportFact>() : null;
        // The set of method functor bases that OWN an on-cycle location. Ownership is the
        // location's own block functor base (longest-match, like TerminationReporter), NOT
        // ItsExporter.methodByLocation: a callee specialised for a call site (e.g.
        // b_gcd_1__nc…) is attributed there to the CALLER, which would wrongly credit the
        // caller (main) with the callee's (gcd's) loop. The functor base b_gcd_… names the
        // real owner regardless of the call-site specialisation tag.
        this.cycleOwnerBases = report && its != null
                ? ReportAssembler.cycleOwnerBases(ItsReachability.locationsOnCycle(its.its), program)
                : java.util.Collections.<String>emptySet();
        // Optional complexity annotation: fold KoAT2 worst-case bounds into the report when
        // --complexity is also requested. Computed per terminating method below; the separate
        // [KoAT] block is then suppressed (the grouped report subsumes it). Null = no bounds.
        this.reportKoat = (report && complexity && KoatProver.isAvailable())
                ? new KoatProver() : null;
        // Plan A — closed-world NUMERIC preconditions (presentationName -> guarded entry).
        // The convex hull of a method's in-program call-site input path-lengths, materialised
        // as a synthetic guarded start functor on the ITS (see ItsExporter). Consumed by the
        // numeric tier in proveOne: a still-UNKNOWN method whose loop ranks under that
        // precondition is proved closed-world. Two provers can rank the guarded entry — KoAT
        // with control-flow refinement when --report --complexity is live (a finite bound is
        // also a termination proof), and RaTI directly (Apron propagates the entry guard as a
        // reachability invariant into the loop), which needs no external tool and so runs on
        // the DEFAULT verdict path too for the RaTI-backed backends. Kill-switch
        // -Dbcterm.numericClosedWorld=false. Inert on a fork-exported ITS (state is transient:
        // attachNumericPreconditions returns empty), so whole-jar runs are unaffected.
        this.numericTier = (backend == Main.Backend.RANKING || backend == Main.Backend.PORTFOLIO)
                && its != null
                && !"false".equals(System.getProperty("bcterm.numericClosedWorld", "true"));
        // Report path keeps its eager attach (before the loop, as always); the default path
        // attaches lazily at the first still-UNKNOWN method, so a program whose methods all
        // prove without it never pays the call-site hull computation.
        this.numericByMethod = reportKoat != null
                ? ItsExporter.attachNumericPreconditions(its)
                : null;
    }

    /** The numeric closed-world entries, attaching them to the ITS on first use. The attach
     *  only ever adds a separately-rooted guarded start location per method (no in-edge into
     *  any existing location), so every already-proved sub-system — and the in-process RaTI
     *  memo keyed on (ITS, entry, cut) — stays valid. */
    private Map<String, ItsExporter.NumericEntry> numericEntries() {
        if (numericByMethod == null)
            numericByMethod = ItsExporter.attachNumericPreconditions(its);
        return numericByMethod;
    }

    /** Proves every method (in bottom-up order when the summary cut is engaged) and prints
     *  the per-method verdict lines. */
    void run(String methodFilter) {
        // Pool for the parallel ranking cascade (rankParallel): tier 1, tier 2 and every
        // tier-3 acyclic specialisation run as concurrent tasks, so size it to the cores
        // (override with -Dbcterm.rankThreads). This bounds the number of simultaneous RaTI
        // child JVMs. Methods are ranked sequentially, so peak concurrency is one method's
        // tasks; daemon threads let the JVM exit even while a cancelled child is torn down.
        rankParallelEnabled = !"false".equals(System.getProperty("bcterm.rankParallel"));
        // The parallel cascade runs a method's tiers as concurrent tasks. It exists to hide the
        // *fork* latency of the per-method RaTI JVMs; in-process every tier drives Apron warm in
        // THIS process, so there is no fork latency to overlap and parallelism buys nothing.
        // It is also unsafe in-process — but the cause is NOT concurrent Apron calls (measured:
        // running the losing tiers to completion, i.e. MORE sustained concurrency, never crashed).
        // The hazard is the cascade cancelling a losing tier with Future.cancel(true), whose
        // Thread.interrupt can hit a worker mid-JNI and corrupt the native heap ("corrupted size
        // vs prev_size", ~1 run in 3 on scrabbly). Since in-process gains nothing from parallelism
        // anyway, force the sequential cascade whenever the in-process path is live (the default);
        // the parallel cascade is reached only in fork mode, where separate address spaces make
        // interruptive cancellation safe.
        boolean ratiInProcess = !"false".equalsIgnoreCase(System.getProperty("bcterm.ratiInProcess", "true"));
        if (ratiInProcess && rankParallelEnabled) {
            rankParallelEnabled = false;
            if (Boolean.getBoolean("bcterm.ratiDebug"))
                System.err.println("[Main] in-process RaTI: forcing sequential cascade (warm proofs gain nothing from parallelism; interruptive cancel is unsafe in-process)");
        }
        int rankThreads = Integer.getInteger("bcterm.rankThreads",
                Math.max(3, Runtime.getRuntime().availableProcessors()));
        // Per-method wall-clock budget (seconds): the aggregate cap over a single method's
        // whole ranking cascade — all tiers and every acyclic specialisation share it, unlike
        // -Dbcterm.ratiTimeout which bounds only each INDIVIDUAL RaTI call. Enforced as a
        // deadline threaded to the leaf proofs: a proof reached after the deadline returns
        // UNKNOWN immediately instead of spawning RaTI, so a method's total time is bounded by
        // the budget plus at most one in-flight proof (which keeps its own ratiTimeout), no
        // matter how many tiers/specialisations the cascade would otherwise try. A curtailed
        // method is sound (UNKNOWN = over-approximation).
        //
        // DEFAULT 0 (disabled): the ranking backend (FarkasRanking) and the SCT fallback are
        // both bounded STRUCTURALLY (rati.invariantMaxLocations, sctMaxClosure/sctMaxArcs), so
        // termination of the analysis no longer depends on a wall-clock timer and verdicts are
        // deterministic regardless of machine speed. Set a positive value only to reinstate a
        // "never hours" guard on adversarial input; the fork/external-process backstops stay.
        methodBudget = Integer.getInteger("bcterm.methodBudget", 0);
        cascadePool = Executors.newFixedThreadPool(rankThreads, r -> {
            Thread t = new Thread(r, "rati-cascade");
            t.setDaemon(true);
            return t;
        });
        // Bottom-up relational-summary cut (-Dbcterm.bottomUpSummary, default OFF): prove
        // methods callees-first and, once a method is UNCONDITIONALLY proved terminating,
        // exclude its body from every later caller's reachable ITS (its input→output summary
        // already rides the caller's continuation edge; the inlined body only re-ranks loops
        // already shown to terminate). Eliminates the O(methods × program) invariant/SCC
        // redundancy of whole-program inlining (cf. BottomUpCallOrder). The cut set grows as
        // the loop descends; it is shared (live) with the RatiProver, set once below.
        // (bottomUp is computed once just after argument parsing — see dropAtExport.)
        cutEntries = bottomUp ? new java.util.HashSet<String>() : null;
        order = null;
        java.util.List<Method> proofOrder;
        if (bottomUp) {
            order = BottomUpCallOrder.from(its.its, its.methodByLocation);
            java.util.Map<String, Method> byName = new java.util.LinkedHashMap<String, Method>();
            for (Method m : program.getMethods().values()) byName.put(m.presentationName(), m);
            proofOrder = new java.util.ArrayList<Method>(byName.size());
            java.util.Set<Method> placed = new java.util.HashSet<Method>();
            for (String name : order.order()) {
                Method m = byName.get(name);
                if (m != null && placed.add(m)) proofOrder.add(m);
            }
            for (Method m : program.getMethods().values()) if (placed.add(m)) proofOrder.add(m);
            rati.setCutEntries(cutEntries);
            if (Boolean.getBoolean("bcterm.ratiDebug"))
                System.err.println("[Main] bottom-up summary cut ENGAGED: " + proofOrder.size() + " methods");
        } else {
            proofOrder = new java.util.ArrayList<Method>(program.getMethods().values());
        }
        if (its != null && Boolean.getBoolean("bcterm.streamProbe")) streamProbe();
        try {
        for (Method m : proofOrder) {
            if (methodFilter != null && !m.getName().equals(methodFilter)) continue;
            anyResult = true;

            // Fail-safe: a method with an unmodelled opcode is not analysed at all
            // (its body would be a corrupted model). Report it honestly as UNKNOWN.
            if (m.isUnsupported()) {
                System.out.printf("[BCTerm] %s : %s  (%s)%n",
                        m.displayName(),
                        TerminationResult.UNKNOWN, m.getUnsupportedReason());
                if (report) reportFacts.add(new ReportAssembler.ReportFact(
                        m, TerminationReport.Bucket.MIGHT_NOT, "unmodelled opcode"));
                continue;
            }

            // T0 acyclic-skip (see above): unconditional TERMINATES, no ranking needed.
            if (acyclicSkip) {
                String entryLoc = its.entryByMethod.get(m.presentationName());
                if (entryLoc != null && !reachesCycle.contains(entryLoc)) {
                    System.out.printf("[BCTerm] %s : %s  (via acyclic)%n",
                            m.displayName(), TerminationResult.TERMINATES);
                    if (report) reportFacts.add(new ReportAssembler.ReportFact(m, TerminationReport.Bucket.ALWAYS,
                            ReportAssembler.reportBigO(reportKoat, its, m, ProofKind.UNCONDITIONAL, null)));
                    continue;
                }
            }

            proveOne(m);
        }
        } finally {
            cascadePool.shutdownNow();
            if (bottomUp) rati.setCutEntries(null);   // do not leak the cut into post-loop proofs
        }
    }

    /**
     * Diagnostic ({@code -Dbcterm.streamProbe}): feasibility measurement for a streamed
     * export/proof overlap. For each method entry, walks its ITS-reachable closure and
     * reports how many fragments PAST its own the closure spans (a caller's fragment
     * references callee-owned locations, so under a fragment-streaming pipeline method i
     * is provable only once fragment maxIdx(i) has arrived). Prints the delay
     * distribution — overall and for the cycle-reaching (real proof cost) methods —
     * then lets the normal loop run. Read-only; no verdict impact.
     */
    private void streamProbe() {
        // Position of each method in the CANONICAL order, or — when the in-process
        // export published a callees-first order (-Dbcterm.streamExport with
        // -Dbcterm.forkExport=never) — in that bottom-up BUILD order, which is the
        // order fragments would arrive over a stream.
        java.util.Map<String, Integer> idx = new java.util.HashMap<String, Integer>();
        int k = 0;
        for (String name : fr.univreunion.bcterm.clp.ReturnSummaries.lastSeedMethodOrder()) {
            if (!idx.containsKey(name)) idx.put(name, k++);
        }
        if (k > 0) System.err.println("[streamProbe] using bottom-up build order (" + k + " seeded)");
        for (Method m : program.getMethods().values()) {
            if (!idx.containsKey(m.presentationName())) idx.put(m.presentationName(), k++);
        }
        java.util.Map<String, java.util.List<String>> succ =
                new java.util.HashMap<String, java.util.List<String>>();
        for (fr.univreunion.bcterm.its.ItsTransition t : its.its.transitions()) {
            java.util.List<String> l = succ.get(t.source().name());
            if (l == null) succ.put(t.source().name(), l = new java.util.ArrayList<String>());
            l.add(t.target().name());
        }
        // Transition-level availability: a method's subsystem is complete once every
        // TRANSITION its closure traverses has been emitted (addTransition registers
        // endpoint locations defensively, so location-level tracking over-reports
        // availability). Requires the in-process export's published positions
        // (-Dbcterm.forkExport=never); falls back to owner attribution otherwise.
        java.util.IdentityHashMap<fr.univreunion.bcterm.its.ItsTransition, Integer> txnPos =
                fr.univreunion.bcterm.clp.ItsExporter.lastTxnPos();
        java.util.Map<String, Integer> buildPos =
                fr.univreunion.bcterm.clp.ItsExporter.lastBuildPos();
        boolean exact = !txnPos.isEmpty();
        if (exact) System.err.println("[streamProbe] using per-transition emit positions (exact)");
        java.util.Map<String, java.util.List<fr.univreunion.bcterm.its.ItsTransition>> outBySrc =
                new java.util.HashMap<String, java.util.List<fr.univreunion.bcterm.its.ItsTransition>>();
        for (fr.univreunion.bcterm.its.ItsTransition t : its.its.transitions()) {
            java.util.List<fr.univreunion.bcterm.its.ItsTransition> l = outBySrc.get(t.source().name());
            if (l == null) outBySrc.put(t.source().name(), l = new java.util.ArrayList<fr.univreunion.bcterm.its.ItsTransition>());
            l.add(t);
        }
        java.util.List<int[]> rows = new java.util.ArrayList<int[]>();   // {ownIdx, maxIdx, cyclic}
        int lateSamples = 0;
        for (Map.Entry<String, String> e : its.entryByMethod.entrySet()) {
            Integer own = exact ? buildPos.get(e.getKey()) : idx.get(e.getKey());
            if (own == null) continue;
            int max = own.intValue();
            String worstLoc = null;
            java.util.Set<String> seen = new java.util.HashSet<String>();
            java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<String>();
            seen.add(e.getValue());
            todo.add(e.getValue());
            while (!todo.isEmpty()) {
                String loc = todo.poll();
                java.util.List<fr.univreunion.bcterm.its.ItsTransition> outs = outBySrc.get(loc);
                if (outs == null) continue;
                for (fr.univreunion.bcterm.its.ItsTransition t : outs) {
                    Integer oi;
                    if (exact) {
                        oi = txnPos.get(t);
                    } else {
                        String owner = its.methodByLocation.get(t.source().name());
                        oi = owner == null ? null : idx.get(owner);
                    }
                    if (oi != null && oi.intValue() > max) { max = oi.intValue(); worstLoc = t.source().name(); }
                    String n = t.target().name();
                    if (seen.add(n)) todo.add(n);
                }
            }
            boolean cyclic = reachesCycle.contains(e.getValue());
            rows.add(new int[]{own.intValue(), max, cyclic ? 1 : 0});
            if (cyclic && max > own.intValue() && ++lateSamples <= 5) {
                System.err.println("[streamProbe] LATE " + e.getKey() + " own=" + own
                        + " closure=" + seen.size() + " need=" + max + " worstSrc=" + worstLoc);
            }
        }
        int total = program.getMethods().size();
        reportDelays("all", rows, total, false);
        reportDelays("cyclic", rows, total, true);
    }

    private static void reportDelays(String tag, java.util.List<int[]> rows, int total,
            boolean cyclicOnly) {
        java.util.List<Integer> delays = new java.util.ArrayList<Integer>();
        int zero = 0, spanEnd = 0;
        for (int[] r : rows) {
            if (cyclicOnly && r[2] == 0) continue;
            int d = r[1] - r[0];
            delays.add(Integer.valueOf(d));
            if (d <= 0) zero++;
            if (r[1] >= total - total / 10) spanEnd++;   // closure reaches the last 10 % of fragments
        }
        if (delays.isEmpty()) { System.err.println("[streamProbe] " + tag + ": none"); return; }
        java.util.Collections.sort(delays);
        int n = delays.size();
        System.err.printf("[streamProbe] %s: n=%d delay=0:%d (%.0f%%) p50=%d p90=%d max=%d closure-in-last-10%%:%d%n",
                tag, n, zero, 100.0 * zero / n,
                delays.get(n / 2), delays.get((int) (n * 0.9)), delays.get(n - 1), spanEnd);
    }

    /** One method's full verdict: the backend dispatch, the Plan A numeric tier, the
     *  verdict line, the report fact and the bottom-up cut update. */
    private void proveOne(Method m) {
        // Diagnostic hook: -Dbcterm.timeMethods reports per-method wall-clock
        // (ms) for the ranking path only — the acyclic-skip / unsupported
        // methods above are O(0) and never reach here. Emitted to stderr so it
        // never pollutes the stdout verdicts; inert when unset. Used to measure
        // the per-method latency DISTRIBUTION (p50/p99/max), to size a hard
        // per-method wall-clock budget rather than chase average throughput.
        long __t0 = System.nanoTime();
        TerminationResult result;
        String via;
        // The verdict's assumption (see ProofKind): UNCONDITIONAL (open-world, any
        // input), CLOSED_WORLD (only because the in-program callers satisfy the
        // call-site meet — gcd(48,36), iter on an acyclic receiver), or ACYCLIC_INPUTS
        // (a speculative acyclic-input specialisation). Surfaced in the verdict line so
        // an exposed entry point is never read as unconditionally terminating.
        ProofKind kind = ProofKind.UNCONDITIONAL;
        // For a conditional (acyclic-input) win, the ITS start functor that proved — its
        // ClpPlContext suffix names the precondition for the report (null otherwise).
        String proofDetail = null;
        // For a Plan A numeric closed-world win: the guarded entry that proved (its rendered
        // precondition feeds the report) and the KoAT bound it carried (null otherwise).
        ItsExporter.NumericEntry numericWin = null;
        ComplexityResult numericBound = null;
        switch (backend) {
            case CTI:
                result = cti.prove(plFile, Main.methodPredicate(m)); via = "cTI";
                if (result != TerminationResult.TERMINATES
                        && proveAcyclicContext(cti, plFile, m)) {
                    result = TerminationResult.TERMINATES; kind = ProofKind.ACYCLIC_INPUTS;
                }
                break;
            case IRANKFINDER:
                result = RankingCascade.proveIrf(irf, its, m.presentationName(), irfAvailable); via = "iRankFinder"; break;
            case RANKING: {
                // The three ranking tiers run CONCURRENTLY (wall-clock max, not sum) with
                // unchanged verdict precedence — see rankParallel. via is always "RaTI";
                // a tier-3 (acyclic-input) win is surfaced as conditional below.
                // -Dbcterm.rankParallel=false restores the sequential cascade (A/B).
                via = "RaTI";
                // Streamed overlap: reuse the verdict the overlap prover already computed
                // during the export (against a byte-identical partial ITS). Absent → prove now.
                RankingCascade.CascadeOutcome __memo =
                        streamMemo == null ? null : streamMemo.get(m.presentationName());
                RankingCascade.CascadeOutcome __o;
                if (__memo != null) {
                    __o = __memo;
                } else {
                    long __deadline = methodBudget > 0
                            ? System.nanoTime() + methodBudget * 1_000_000_000L : 0L;
                    __o = rankParallelEnabled
                            ? RankingCascade.rankParallel(cascadePool, rati, its, m.presentationName(), __deadline)
                            : RankingCascade.rankSequential(rati, its, m.presentationName(), __deadline);
                }
                result = __o.result;
                kind = __o.kind;
                proofDetail = __o.detail;
                break;
            }
            default: { // PORTFOLIO — in-house provers first (RaTI, then iRF), then cTI.
                // RaTI (in-house Farkas/ADFG ranking) and iRankFinder are sound:
                // only a real ranking certificate yields TERMINATES, so they are
                // tried first. cTI is the paper-faithful affine CLP(PL) backend; its
                // affine level mapping (CLP(N)) is corroborated for recursions whose
                // progress variable stays non-negative, while the path-length model
                // lets integer locals go negative (Def 24). A domain guard therefore
                // confines cTI to the non-negative recursion class; outside it the
                // in-house provers' verdict stands. Verdicts are attributed "via cTI"
                // when the affine backend supplies them.
                result = RankingCascade.proveRanking(rati, its, m.presentationName()); via = "RaTI";
                // Closed-world guaranteed-context proof: unconditional, RaTI-sound,
                // on the method's call-site-meet start functor (the whole-program
                // result for a method only a possibly-cyclic input kept UNKNOWN).
                if (result != TerminationResult.TERMINATES) {
                    TerminationResult g = RankingCascade.proveGuaranteedRanking(rati, its, m.presentationName());
                    if (g == TerminationResult.TERMINATES) { result = g; via = "RaTI"; kind = ProofKind.CLOSED_WORLD; }
                }
                if (result != TerminationResult.TERMINATES && irfAvailable) {
                    TerminationResult r = RankingCascade.proveIrf(irf, its, m.presentationName(), true);
                    if (r == TerminationResult.TERMINATES) { result = r; via = "iRankFinder"; }
                }
                // Affine CLP(PL) backend (cTI), confined to its corroborated domain:
                // taken only when the method's recursion stays non-negative, the
                // class on which its level mapping is established. Outside it, the
                // in-house provers' verdict stands.
                boolean outsideAffineDomain = NegativeRecursionGuard.mayRecurseNegative(
                        its.its, its.entryByMethod.get(m.presentationName()));
                if (result != TerminationResult.TERMINATES && !outsideAffineDomain) {
                    TerminationResult r = cti.prove(plFile, Main.methodPredicate(m));
                    if (r == TerminationResult.TERMINATES) { result = r; via = "cTI"; }
                }
                // Conditional (acyclic-input) tier — in-house ranker first, then cTI.
                if (result != TerminationResult.TERMINATES) {
                    String w = RankingCascade.proveAcyclicRankingWhich(rati, its, m.presentationName(), 0L);
                    if (w != null) { result = TerminationResult.TERMINATES; via = "RaTI"; kind = ProofKind.ACYCLIC_INPUTS; proofDetail = w; }
                }
                if (result != TerminationResult.TERMINATES && !outsideAffineDomain
                        && proveAcyclicContext(cti, plFile, m)) {
                    result = TerminationResult.TERMINATES; via = "cTI"; kind = ProofKind.ACYCLIC_INPUTS;
                }
            }
        }
        // Plan A — closed-world NUMERIC tier. A method still UNKNOWN after every backend
        // may yet terminate because its in-program callers only ever pass inputs under
        // which its loop ranks (stride: while(i<n)i+=step diverges for step<=0 open-world,
        // but every caller passes step>=1). Prove it from the synthetic guarded entry,
        // whose single in-edge carries the call-site hull. Holds at every actual entry
        // (the convex hull over the call sites), so it is CLOSED_WORLD — never an
        // open-world claim. On the --report --complexity path KoAT's control-flow
        // refinement goes first (a FINITE bound proves termination AND yields the bound);
        // on the default path — and as the fallback when the bound is genuinely infinite —
        // RaTI ranks the guarded entry directly (see numericTier).
        if (result != TerminationResult.TERMINATES && (reportKoat != null || numericTier)) {
            ItsExporter.NumericEntry ne = numericEntries().get(m.presentationName());
            if (ne != null) {
                ComplexityResult nc = reportKoat != null
                        ? KoatBounds.complexityForEntryCfr(reportKoat, its, ne.functor)
                        : null;
                if (nc != null && nc.isFinite()) {
                    result = TerminationResult.TERMINATES;
                    via = "KoAT";
                    kind = ProofKind.CLOSED_WORLD;
                    numericWin = ne;
                    numericBound = nc;
                } else {
                    // Decouple the TERMINATION witness from the finite-bound witness. A
                    // finite KoAT bound proves both at once, but a caller domain that is
                    // positive yet UNBOUNDED ABOVE (subtractive gcd for a>=1,b>=1) makes
                    // the cost genuinely infinite (KoAT returns inf) while the method still
                    // terminates. Prove that termination directly: RaTI ranks the synthetic
                    // guarded entry (koat_numinit_<base>), whose single in-edge carries the
                    // call-site hull, so Apron propagates the precondition as a reachability
                    // invariant into the loop. A ranking there is a sound closed-world
                    // termination proof with NO complexity claim (numericBound left null).
                    TerminationResult rt = RankingCascade.proveRatiFrom(rati, its, ne.functor, 0L);
                    if (rt == TerminationResult.TERMINATES) {
                        result = TerminationResult.TERMINATES;
                        via = "RaTI";
                        kind = ProofKind.CLOSED_WORLD;
                        numericWin = ne;
                        numericBound = null;
                    }
                }
            }
        }
        // For an UNKNOWN verdict, say WHY when we can: a method blocked only on
        // external/library callees (no loop of its own) terminates structurally
        // and the advisory points at the calls to review for billing, distinct
        // from a genuine non-rankable loop (poja_deploy_gate TODO #4).
        String reason = null;
        if (result == TerminationResult.UNKNOWN) {
            reason = ExternalCallAdvisor.scan(m, program).unknownReason();
        }
        String qualifier = "";
        if (result == TerminationResult.TERMINATES) {
            if (kind == ProofKind.CLOSED_WORLD) qualifier = "closed-world, ";
            else if (kind == ProofKind.ACYCLIC_INPUTS) qualifier = "acyclic inputs, ";
        }
        // Under -Dbcterm.report, probe a still-UNKNOWN method for proven non-termination
        // (RaTI recurrent set, exit 3) ONCE: it feeds both the visible verdict line and
        // the grouped report's NEVER bucket. UNKNOWN = "no ranking found" (termination
        // unproved); the probe answers the DISTINCT question "is non-termination proved?"
        // — so the suffix is not a contradiction. Gated by `report`, so the default
        // [BCTerm] line the gate parses is byte-identical.
        boolean nonTerm = report && result == TerminationResult.UNKNOWN
                && RankingCascade.provesNonTerm(rati, its, m.presentationName());
        // SOUND program-level non-termination (opt-in, -Dbcterm.nonTermRealizable): unlike
        // the report probe above, this discharges the path-length over-approximation — the
        // recurrent witness is EXACT, bounded and reached from a concrete entry — so it may
        // change the EMITTED verdict, not just the report bucket, and it fires whether or not
        // `--report` is on. Default OFF ⇒ the [BCTerm] line the gate parses is byte-identical.
        boolean certifiedNonTerm = result == TerminationResult.UNKNOWN
                && Boolean.getBoolean("bcterm.nonTermRealizable")
                && RankingCascade.certifiesNonTerm(rati, its, m.presentationName());
        if (nonTerm || certifiedNonTerm) {
            // A recurrent set was proved: show the verdict as NONTERMINATES outright,
            // not "UNKNOWN … ; proven" — the word UNKNOWN alone reads as "no result".
            // A realizable (sound) certificate outranks the report-only ITS-level probe.
            String how = certifiedNonTerm ? "proven via realizable recurrent set"
                                          : "proven via RaTI recurrent set";
            System.out.printf("[BCTerm] %s : NONTERMINATES  (%s)%n", m.displayName(), how);
        } else {
            System.out.printf("[BCTerm] %s : %s  (%svia %s%s)%n",
                    m.displayName(), result,
                    qualifier, via,
                    reason != null ? "; " + reason : "");
        }
        if (report) reportFacts.add(ReportAssembler.classifyForReport(m, result, kind, nonTerm || certifiedNonTerm, its, proofDetail, reportKoat, numericWin, numericBound));
        if (Boolean.getBoolean("bcterm.timeMethods")) {
            System.err.printf("[timeMethod] %.1f %s %s%n",
                    (System.nanoTime() - __t0) / 1e6, result, m.displayName());
        }
        // Once UNCONDITIONALLY proved terminating, this method's body may be cut from
        // every later caller's reachable ITS. Only the unconditional verdict qualifies:
        // a conditional (acyclic-input) proof does not hold at a possibly-cyclic call
        // site, so cutting it there would be unsound. The set is mutated in place and
        // read live by RatiProver (already handed it above); the bottom-up order
        // guarantees a callee is added before any of its callers is proved.
        // A CLOSED_WORLD proof still holds at every ACTUAL in-program call site (it IS
        // the call-site meet), so cutting the callee from its callers stays whole-program
        // sound — only the speculative ACYCLIC_INPUTS tier does not generalise to a
        // possibly-cyclic call site and must not be cut.
        // A numeric closed-world win (numericWin != null) is excluded from the cut: its
        // proof rides KoAT's CFR over the guarded entry, not the inlined body summary the
        // cut relies on, so conservatively keep such a callee's body in its callers' ITS.
        if (bottomUp && result == TerminationResult.TERMINATES
                && kind != ProofKind.ACYCLIC_INPUTS && numericWin == null) {
            cutEntries.addAll(order.entryFunctors(m.presentationName()));
        }
    }

    /** Renders the grouped report after the loop (no-op unless {@code -Dbcterm.report}). */
    void printReport() {
        if (!report) return;
        System.out.println();   // separate from the [BCTerm] per-method lines above
        java.util.List<TerminationReport.Entry> reportEntries =
                ReportAssembler.buildReportEntries(reportFacts, cycleOwnerBases, its, program);
        // -Dbcterm.reportJson emits the machine-readable form for a CI/deploy gate that
        // keys on the verdict; the prose report stays the default.
        if (Boolean.getBoolean("bcterm.reportJson"))
            System.out.print(TerminationReport.formatJson(
                    program.getName(), reportFacts.size(), reportEntries));
        else
            System.out.print(TerminationReport.format(
                    program.getName(), reportFacts.size(), reportEntries));
    }

    /**
     * Whether some acyclic-input specialisation {@code m_<base>__nc…} of the
     * method proves terminating with cTI. These context predicates carry the
     * STRICT path-length decrease that the default (possibly-cyclic) context
     * lacks, so they prove list/tree traversals for acyclic inputs. Returns
     * {@code true} as soon as one proves.
     */
    private static boolean proveAcyclicContext(BinTermProver cti, File plFile, Method m) {
        for (String pred : acyclicContextPredicates(plFile, "m_" + m.functorBase())) {
            if (cti.prove(plFile, pred) == TerminationResult.TERMINATES) return true;
        }
        return false;
    }

    /**
     * Method-entry predicate names {@code <base>__nc…} appearing as clause heads
     * in the emitted CLP — the acyclic-input context specialisations of {@code base}.
     */
    private static java.util.List<String> acyclicContextPredicates(File plFile, String base) {
        java.util.LinkedHashSet<String> preds = new java.util.LinkedHashSet<String>();
        java.util.regex.Pattern head = java.util.regex.Pattern.compile(
                "^(" + java.util.regex.Pattern.quote(base) + "__nc[A-Za-z0-9_]*)\\(");
        try {
            for (String line : Files.readAllLines(plFile.toPath(), StandardCharsets.UTF_8)) {
                java.util.regex.Matcher mt = head.matcher(line);
                if (mt.find()) preds.add(mt.group(1));
            }
        } catch (IOException e) {
            // Empty list degrades to "no acyclic-context predicates" (the T0 skip
            // just doesn't fire); still surface the read failure.
            System.err.println("[Main] could not read " + plFile + " for acyclic-context scan — " + e.getMessage());
        }
        return new java.util.ArrayList<String>(preds);
    }
}
