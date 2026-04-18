package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import fr.univreunion.bcterm.clp.BottomUpCallOrder;
import fr.univreunion.bcterm.clp.ClpPlExporter;
import fr.univreunion.bcterm.clp.ExportOptions;
import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.clp.PolyClpRelationBuilder;
import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.ItsLocation;
import fr.univreunion.bcterm.its.ItsReachability;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.CetaProver;
import fr.univreunion.bcterm.solver.ComplexityResult;
import fr.univreunion.bcterm.solver.IRankFinderProver;
import fr.univreunion.bcterm.solver.NegativeRecursionGuard;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationReport;
import fr.univreunion.bcterm.solver.SizeChangeTermination;
import fr.univreunion.bcterm.solver.KoatProver;
import fr.univreunion.bcterm.solver.TerminationReporter;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * BCTerm pipeline entry point.
 *
 * <p>Pipeline (Spoto-Mesnard-Payet TOPLAS 2010):
 * <pre>
 *   .class → ClassFileImporter → Program
 *          → path-length analyses
 *          → CLP(PL) export (Def 53)  ──→ cTI            (faithful reproduction)
 *          → Integer Transition System ──→ RaTI / iRankFinder (lexicographic / multiphase ranking)
 *          → TERMINATES / UNKNOWN per method
 * </pre>
 *
 * <p>Usage: {@code bcterm <Example.class> [method] [--ranking|--portfolio|--cti|--irankfinder] [--koat]}
 * <ul>
 *   <li>{@code --ranking} (default): the in-house Farkas/ADFG lexicographic ranking
 *       synthesiser only (RaTI) — sound and self-contained (no external tool). It is
 *       the sole default backend: across the TPDB/Julia09 corpus it proves at least as
 *       much as the affine CLP(PL) backend on every case, so the latter is not needed.</li>
 *   <li>{@code --portfolio}: the in-house ranking, then iRankFinder, then the affine
 *       CLP(PL) backend, reporting a method TERMINATES as soon as a backend proves it
 *       (opt-in; the CLP(PL) fallback is not exercised by the default path).</li>
 *   <li>{@code --cti}: the affine CLP(PL) backend only (opt-in, paper-faithful).</li>
 *   <li>{@code --irankfinder}: iRankFinder only (external ranking backend, needs Docker).</li>
 *   <li>{@code --koat}: also write each method's KoAT-format ITS next to the .class.</li>
 * </ul>
 * The CLP(PL) source is always written to a {@code .pl} next to the {@code .class}.
 */
public final class Main {

    private Main() {}

    /**
     * In-process SCT tier-1 of the "pure Julia" cascade: an SCT-provable method is
     * discharged TERMINATES without spawning RaTI. Default ON — verified at whole-jar
     * scale (Kitten 1201 methods, 0 verdict regression, +1 method proven) and independent
     * of CeTA, which certifies via its own RaTI {@code --cpf} path (see {@code runCertify}).
     * Disable with {@code -Dbcterm.sctFirst=false}.
     */
    private static final boolean SCT_FIRST = Boolean.parseBoolean(System.getProperty("bcterm.sctFirst", "true"));

    // -Dbcterm.timeSct: attribute the proof loop's non-RaTI overhead. proofSplit already
    // measures the in-process RaTI bridge+engine; this measures the two other proof-loop
    // costs it cannot see — the SCT last-resort fallback (a PSPACE size-change closure run
    // on every RaTI-UNKNOWN, i.e. the hard methods) and the cascade wall around the RaTI
    // calls. Dumped once at JVM exit. Inert when unset (a plain boolean read on a cheap path).
    private static final boolean TIME_SCT = Boolean.getBoolean("bcterm.timeSct");
    private static final java.util.concurrent.atomic.AtomicLong SCT_NS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SCT_CALLS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SCT_WINS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong CASCADE_NS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong CASCADE_N =
            new java.util.concurrent.atomic.AtomicLong();
    static {
        if (TIME_SCT) Runtime.getRuntime().addShutdownHook(new Thread(() ->
                System.err.println(String.format(
                        "[timeSct] sct=%.1fs calls=%d wins=%d | cascade=%.1fs n=%d",
                        SCT_NS.get() / 1e9, SCT_CALLS.get(), SCT_WINS.get(),
                        CASCADE_NS.get() / 1e9, CASCADE_N.get()))));
    }

    private enum Backend { CTI, IRANKFINDER, RANKING, PORTFOLIO }

    public static void main(String[] args) throws IOException {
        // Fail fast on a misspelled -Dbcterm.*/rati.*/binterm.*/sct.* flag: the readers
        // are scattered getProperty calls that silently ignore unknown keys, which is
        // fatal for safety kill-switches. CLI entry only — tests set properties directly.
        Flags.rejectUnknown();
        String classArg = null, methodFilter = null;
        // Internal: when set, this JVM is the ITS-export subprocess — it computes the
        // whole-program ITS (the only Apron-heavy phase) and serialises it to this file,
        // then exits so the OS reclaims every native polyhedron. See forkItsExport.
        String forkOut = null;
        // Default: RaTI (in-house ranking) ALONE. It dominates the affine CLP(PL)
        // backend across the TPDB/Julia09 corpus, so it is the sole default; cTI and
        // the portfolio remain available opt-in (--cti / --portfolio).
        Backend backend = Backend.RANKING;
        boolean dumpKoat = false;
        boolean complexity = false;
        boolean crossCheck = false;
        boolean certify = false;
        boolean acyclicStats = false;

        for (String a : args) {
            if (a.equals("--cti")) backend = Backend.CTI;
            else if (a.equals("--irankfinder") || a.equals("--irf")) backend = Backend.IRANKFINDER;
            else if (a.equals("--ranking")) backend = Backend.RANKING;
            else if (a.equals("--portfolio")) backend = Backend.PORTFOLIO;
            else if (a.equals("--koat")) dumpKoat = true;
            else if (a.equals("--complexity")) complexity = true;
            else if (a.equals("--cross-check")) crossCheck = true;
            else if (a.equals("--certify")) certify = true;
            else if (a.equals("--acyclic-stats")) acyclicStats = true;
            else if (a.startsWith("--__its-fork=")) forkOut = a.substring("--__its-fork=".length());
            else if (a.startsWith("--")) { System.err.println("Unknown option: " + a); System.exit(64); }
            else if (classArg == null) classArg = a;
            else if (methodFilter == null) methodFilter = a;
        }
        if (classArg == null) {
            System.err.println("Usage: bcterm <Example.class> [method] "
                    + "[--ranking|--portfolio|--cti|--irankfinder] [--koat] [--complexity] "
                    + "[--cross-check] [--certify]");
            System.exit(64);
        }
        File classFile = new File(classArg);
        if (!classFile.isFile()) {
            System.err.println("Not a regular file: " + classFile);
            System.exit(66);
        }

        // The bottom-up summary cut (proof-time, applied in RatiItsBridge) removes a
        // terminating callee's whole body from every caller's reachable ITS, which
        // subsumes the clause-(6) divergent drop for the in-process proof. So when the
        // cut is active and nothing consumes the *exported* ITS directly, the drop's
        // O(callees) certification proofs are pure waste and are skipped — measured
        // -207s / -1.1 GB on Kitten with byte-identical verdicts (693/83). The drop is
        // kept whenever the exported ITS is itself a consumer (koat dump / certify /
        // cross-check / complexity): there the cut does not apply, so CeTA stays
        // byte-identical. Computed here (before the export-fork branch) so the parent,
        // the in-process path, and the forked child all agree. On by default
        // (Kitten 693/83 byte-id); disable with -Dbcterm.bottomUpSummary=false, which
        // makes this equal divergentDrop, i.e. the pre-cut behaviour.
        final boolean bottomUp = (backend == Backend.RANKING || backend == Backend.PORTFOLIO)
                && Boolean.parseBoolean(System.getProperty("bcterm.bottomUpSummary", "true"));
        final boolean dropAtExport = PolyClpRelationBuilder.divergentDrop
                && !(bottomUp && !dumpKoat && !certify && !crossCheck && !complexity && !acyclicStats);

        // Lazy supporting invariants (RaTI): the bottom-up cut leaves a residue of
        // genuinely hard SCCs, so computing the Apron invariant fixpoint eagerly for
        // every method's reachable graph wastes it on the easy mass — measured 92.7s
        // over 198 fixpoints of which a proof actually needed only 28. RaTI's lazy path
        // ranks once without invariants and pays the fixpoint only for an SCC left
        // unranked. Coupled to the bottom-up opt-in (validated together: Kitten engine
        // -78s byte-identical 693/83, 0 corpus divergence). CeTA is unaffected: the
        // certificate comes from the forked `rati.jar --cpf` child (CetaProver), a
        // separate process that does not inherit this property and keeps the eager,
        // byte-stable path. Set on the parent JVM, before any in-process proof loads
        // FarkasRanking; an explicit -Drati.lazyInvariants=false still overrides.
        if (bottomUp && System.getProperty("rati.lazyInvariants") == null)
            System.setProperty("rati.lazyInvariants", "true");

        // -Dbcterm.timeMethods also reports coarse PHASE wall-clock (load / ITS
        // export / verdict loop) to stderr — the per-method ranking timing alone
        // misses the dominant cost, which at whole-jar scale is the ReturnSummaries
        // fixpoint inside the ITS export, not the ranking. Inert when unset.
        boolean timePhases = Boolean.getBoolean("bcterm.timeMethods");
        long __tLoad0 = System.nanoTime();
        Program program = ClassFileImporter.fromFile(classFile);
        double __msLoad = (System.nanoTime() - __tLoad0) / 1e6;
        if (timePhases) System.err.printf("[timePhase] %.0f load%n", __msLoad);

        // --- ITS-export subprocess (internal) ---------------------------------
        // The whole-program ITS build (ReturnSummaries' Def 50/51 fixpoint) is the only
        // phase that allocates native Apron polyhedra, and at whole-jar scale it does so
        // faster than Apron's Cleaner reclaims them (a throughput imbalance, not a leak),
        // so a long-lived process accumulates gigabytes of dead native memory. We run it
        // in a throwaway child that produces the (pure-integer, Apron-free) ITS, writes
        // it out and exits — the OS then frees all native backing. The parent reads the
        // ITS and never touches Apron. The produced Result is identical to an in-process
        // export, so this changes RAM/locality only, never a verdict.
        if (forkOut != null) {
            long __tChildExp0 = System.nanoTime();
            ItsExporter.Result r;
            if (dropAtExport && RatiProver.isAvailable()) {
                // Collect drop candidates DURING the initial export (sink threaded in),
                // so the refinement reuses them instead of re-running the fixpoint.
                java.util.Set<String> candidates = new java.util.LinkedHashSet<String>();
                r = ItsExporter.export(program, java.util.Collections.<String>emptySet(), candidates);
                r = refineWithDivergentDrop(program, r, candidates);
            } else {
                r = ItsExporter.export(program);
            }
            java.util.List<String> unsupported = new java.util.ArrayList<String>();
            for (Method m : program.getMethods().values()) {
                if (m.isUnsupported()) unsupported.add(m.presentationName());
            }
            try (java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(
                    new java.io.BufferedOutputStream(new java.io.FileOutputStream(forkOut)))) {
                oos.writeObject(new ExportPayload(r, unsupported));
            }
            if (timePhases) {
                // Fig.17-comparable export-side split, printed from the child where the
                // PA (cyclicity/preliminary) and PL (return-summary/path-length) fixpoints
                // actually run — the parent's forked path only deserialises and so reports 0.
                double __paC = fr.univreunion.bcterm.clp.ItsExporter.paMillis();
                double __plC = fr.univreunion.bcterm.clp.ItsExporter.plMillis();
                double __expC = (System.nanoTime() - __tChildExp0) / 1e6;
                System.err.printf(
                    "[timeJulia-export] PR=%.0f PA=%.0f PL=%.0f export-other=%.0f export-total=%.0f ms%n",
                    __msLoad, __paC, __plC, Math.max(0.0, __expC - __paC - __plC), __expC);
            }
            return;   // child done — JVM exit reclaims every native polyhedron
        }

        // --- CLP(PL) export — only when a consumer needs it -------------------
        // The faithful Def 53 clause (5)/(6) program is read SOLELY by the affine
        // CLP(PL) backend (cTI): the CTI and PORTFOLIO backends prove from it, and
        // --cross-check audits against it. RaTI and iRankFinder prove from the ITS
        // alone, so on those paths the .pl is pure overhead (a wasted abstraction
        // pass and an unread file) and is skipped — generate only what the requested
        // backend needs.
        //
        // When it IS written, the divergent-clause DROP (sound cTI analogue of
        // BinTerm's per-SCC ranking) is on by default: a first cTI pass over the FULL
        // sound CLP certifies which callees terminate for EVERY input (their clause
        // (6) is then redundant and omitted, letting cTI rank a loop-with-call
        // traversal). Skipped for the ITS backends or when cTI is absent, and
        // disable-able with -Dbcterm.divergentDrop=false.
        File plFile = siblingFile(classFile, ".pl");
        boolean needsPl = backend == Backend.CTI || backend == Backend.PORTFOLIO || crossCheck;
        boolean dropOn = needsPl && PolyClpRelationBuilder.divergentDrop
                && backend != Backend.IRANKFINDER && backend != Backend.RANKING
                && BinTermProver.findCtiSrc() != null;
        if (needsPl) {
            if (dropOn) {
                // Pass 1 writes the full sound CLP to plFile and returns the certified
                // callees. Only if some callee qualifies do we re-export with drops —
                // otherwise plFile already holds the correct (drop-free) program.
                java.util.Set<String> certified = certifyUniversalCallees(program, plFile);
                if (!certified.isEmpty()) {
                    try (PrintWriter pw = new PrintWriter(plFile)) {
                        pw.print(ClpPlExporter.export(program, ExportOptions.dropping(certified)));
                    }
                }
            } else {
                try (PrintWriter pw = new PrintWriter(plFile)) { pw.print(ClpPlExporter.export(program)); }
            }
            System.out.println("[BCTerm] CLP(PL) written to: " + plFile.getAbsolutePath());
        }

        // --- Whole-program Integer Transition System (for iRankFinder / KoAT dump / complexity) ---
        ItsExporter.Result its = null;
        long __tIts0 = System.nanoTime();
        if (backend != Backend.CTI || dumpKoat || complexity || crossCheck || certify || acyclicStats) {
            // For a large program the ITS build's transient native Apron memory outpaces
            // the Cleaner, so do it in a throwaway subprocess that frees it all on exit
            // (forkItsExport); small inputs export in-process (no fork overhead, identical
            // result). The RaTI-backed clause-(6) drop below — a callee RaTI certifies
            // terminating never diverges, so its divergent edge is infeasible and removed,
            // letting a straight-line caller (Diff.main) rank — runs inside whichever path.
            if (shouldForkExport(program)) {
                its = forkItsExport(args, program, dropAtExport);
            } else if (dropAtExport && RatiProver.isAvailable()) {
                // Harvest drop candidates in the same export that builds the ITS (sink
                // threaded in), so refineWithDivergentDrop reuses them rather than running
                // a second full ReturnSummaries fixpoint just to collect the set.
                java.util.Set<String> candidates = new java.util.LinkedHashSet<String>();
                its = ItsExporter.export(program, java.util.Collections.<String>emptySet(), candidates);
                its = refineWithDivergentDrop(program, its, candidates);
            } else {
                its = ItsExporter.export(program);
            }
        }
        double __msIts = (System.nanoTime() - __tIts0) / 1e6;
        if (timePhases) System.err.printf("[timePhase] %.0f itsExport%n", __msIts);
        if (dumpKoat && its != null) {
            File koatDir = siblingFile(classFile, ".koat.d");
            koatDir.mkdirs();
            for (Map.Entry<String, String> e : its.entryByMethod.entrySet()) {
                // Sanitise the presentation name: a qualified key (Class.m on a name
                // collision) carries '/' from the internal class name, which would be
                // read as a path separator and abort the whole dump.
                File f = new File(koatDir, Program.sanitize(e.getKey()) + ".koat");
                // Prefer the closed-world guaranteed-context sub-system when the method
                // has one: it is the whole-program-sound ITS whose termination implies
                // the program's (the default context is the worst-case over-approximation
                // a possibly-cyclic input leaves unprovable). Matches the certify path.
                String entry = its.guaranteedEntryByMethod.getOrDefault(e.getKey(), e.getValue());
                Files.write(f.toPath(),
                        KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            }
            System.out.println("[BCTerm] KoAT ITS written to: " + koatDir.getAbsolutePath() + "/");
        }

        // --- T0 measurement (--acyclic-stats) ----------------------------------
        // How many methods terminate trivially: their entry location cannot reach any
        // control cycle in the COMPLETE inter-procedural ITS (no back-edge, no call or
        // divergent edge into a loop, no unsupported step). Each such method is a RaTI
        // spawn we can skip — the count is the real ROI of the acyclic-skip optimisation.
        if (acyclicStats && its != null) {
            reportAcyclicStats(its.its, its.entryByMethod, methodFilter);
            return;
        }

        BinTermProver cti = new BinTermProver();
        IRankFinderProver irf = new IRankFinderProver();
        RatiProver rati = new RatiProver();
        boolean usesIrf = backend == Backend.IRANKFINDER || backend == Backend.PORTFOLIO;
        boolean irfAvailable = usesIrf && IRankFinderProver.isAvailable();
        if (usesIrf && !irfAvailable) {
            System.err.println("[BCTerm] iRankFinder image '" + IRankFinderProver.IMAGE
                    + "' not found — build it with:");
            System.err.println("           docker build -t " + IRankFinderProver.IMAGE
                    + " -f solvers/irankfinder.Dockerfile solvers/irankfinder");
        }
        boolean usesRati = backend == Backend.RANKING || backend == Backend.PORTFOLIO;
        if (usesRati && !RatiProver.isAvailable()) {
            System.err.println("[BCTerm] RaTI jar not found — initialise and build the submodule with:");
            System.err.println("           git submodule update --init && (cd rati && mvn -q package)");
        }

        // --- Backend cross-validation (--cross-check) --------------------------
        // For every method, compare the verdicts of the available backends — the
        // affine CLP(PL) backend (cTI), the in-house Farkas/ADFG prover (RaTI) and
        // iRankFinder — and classify where each TERMINATES verdict's support rests:
        // confirmed by a sound prover, supported by the affine backend alone, or
        // affine-alone but outside the domain guard. Flags verdict disagreements for
        // review. A separate read-only mode; it does not change any verdict.
        if (crossCheck) {
            runCrossCheck(program, plFile, its, cti, irf, rati, irfAvailable, methodFilter);
            return;
        }

        // --- Formal certification (--certify) ----------------------------------
        // For every method RaTI proves terminating, export a CPF certificate and have
        // CeTA (Isabelle/HOL-verified) machine-check it. A read-only assurance pass:
        // CERTIFIED is a formal proof the path-length ITS terminates; REJECTED would flag
        // an exporter / ranking-soundness bug; NOT-EXPORTABLE is a proof shape not yet
        // encoded. It does not change any verdict.
        if (certify) {
            runCertify(program, its, methodFilter);
            return;
        }

        // T0 acyclic-skip: a method whose ITS-reachable subgraph is a finite DAG (no
        // back-edge, no call/divergent edge into a cycle, no unmodelled step) terminates
        // for ALL inputs — a finite DAG has no infinite run whatever the heap. We then
        // report TERMINATES with zero LP and zero RaTI subprocess. Sound (the ITS
        // over-approximates runs; an unsupported transition keeps its source "cyclic"),
        // and verdict-faithful to what RaTI returns on an acyclic system ("no non-trivial
        // SCC — trivially terminating"). Computed once over the whole inter-procedural
        // graph. Kill-switch -Dbcterm.acyclicSkip=false restores the spawn-everything path
        // for A/B verification.
        boolean acyclicSkip = !"false".equals(System.getProperty("bcterm.acyclicSkip"));
        Set<String> reachesCycle = acyclicSkip
                ? ItsReachability.locationsReachingCycle(its.its)
                : java.util.Collections.<String>emptySet();

        // Grouped end-of-run termination report (-Dbcterm.report=true): an opt-in, generic
        // presentation of the same per-method verdicts, sorted into the four ProofKind
        // buckets. Accumulated as the verdict loop runs; printed after it. The per-method
        // [BCTerm] lines are untouched, so nothing the gate scripts parse changes.
        boolean report = Boolean.getBoolean("bcterm.report");
        java.util.List<ReportFact> reportFacts =
                report ? new java.util.ArrayList<ReportFact>() : null;
        // The set of method functor bases that OWN an on-cycle location. Ownership is the
        // location's own block functor base (longest-match, like TerminationReporter), NOT
        // ItsExporter.methodByLocation: a callee specialised for a call site (e.g.
        // b_gcd_1__nc…) is attributed there to the CALLER, which would wrongly credit the
        // caller (main) with the callee's (gcd's) loop. The functor base b_gcd_… names the
        // real owner regardless of the call-site specialisation tag.
        Set<String> cycleOwnerBases = report
                ? cycleOwnerBases(ItsReachability.locationsOnCycle(its.its), program)
                : java.util.Collections.<String>emptySet();
        // Optional complexity annotation: fold KoAT2 worst-case bounds into the report when
        // --complexity is also requested. Computed per terminating method below; the separate
        // [KoAT] block is then suppressed (the grouped report subsumes it). Null = no bounds.
        KoatProver reportKoat = (report && complexity && KoatProver.isAvailable())
                ? new KoatProver() : null;
        // Plan A — closed-world NUMERIC preconditions (presentationName -> guarded entry).
        // The convex hull of a method's in-program call-site input path-lengths, materialised
        // as a synthetic guarded start functor on the ITS (see ItsExporter). Used as a report
        // tier below: a still-UNKNOWN method whose loop ranks under that precondition is proved
        // closed-world via KoAT's control-flow refinement. Needs KoAT (the bound IS the proof),
        // so it is computed only when reportKoat is live; never on the default verdict path.
        Map<String, ItsExporter.NumericEntry> numericByMethod = reportKoat != null
                ? ItsExporter.attachNumericPreconditions(its)
                : java.util.Collections.<String, ItsExporter.NumericEntry>emptyMap();

        boolean anyResult = false;
        long __tLoop0 = System.nanoTime();
        // Pool for the parallel ranking cascade (rankParallel): tier 1, tier 2 and every
        // tier-3 acyclic specialisation run as concurrent tasks, so size it to the cores
        // (override with -Dbcterm.rankThreads). This bounds the number of simultaneous RaTI
        // child JVMs. Methods are ranked sequentially, so peak concurrency is one method's
        // tasks; daemon threads let the JVM exit even while a cancelled child is torn down.
        boolean rankParallelEnabled = !"false".equals(System.getProperty("bcterm.rankParallel"));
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
        int methodBudget = Integer.getInteger("bcterm.methodBudget", 0);
        ExecutorService cascadePool = Executors.newFixedThreadPool(rankThreads, r -> {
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
        java.util.Set<String> cutEntries = bottomUp ? new java.util.HashSet<String>() : null;
        BottomUpCallOrder order = null;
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
                if (report) reportFacts.add(new ReportFact(
                        m, TerminationReport.Bucket.MIGHT_NOT, "unmodelled opcode"));
                continue;
            }

            // T0 acyclic-skip (see above): unconditional TERMINATES, no ranking needed.
            if (acyclicSkip) {
                String entryLoc = its.entryByMethod.get(m.presentationName());
                if (entryLoc != null && !reachesCycle.contains(entryLoc)) {
                    System.out.printf("[BCTerm] %s : %s  (via acyclic)%n",
                            m.displayName(), TerminationResult.TERMINATES);
                    if (report) reportFacts.add(new ReportFact(m, TerminationReport.Bucket.ALWAYS,
                            reportBigO(reportKoat, its, m, ProofKind.UNCONDITIONAL, null)));
                    continue;
                }
            }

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
                    result = cti.prove(plFile, methodPredicate(m)); via = "cTI";
                    if (result != TerminationResult.TERMINATES
                            && proveAcyclicContext(cti, plFile, m)) {
                        result = TerminationResult.TERMINATES; kind = ProofKind.ACYCLIC_INPUTS;
                    }
                    break;
                case IRANKFINDER:
                    result = proveIrf(irf, its, m.presentationName(), irfAvailable); via = "iRankFinder"; break;
                case RANKING: {
                    // The three ranking tiers run CONCURRENTLY (wall-clock max, not sum) with
                    // unchanged verdict precedence — see rankParallel. via is always "RaTI";
                    // a tier-3 (acyclic-input) win is surfaced as conditional below.
                    // -Dbcterm.rankParallel=false restores the sequential cascade (A/B).
                    via = "RaTI";
                    long __deadline = methodBudget > 0
                            ? System.nanoTime() + methodBudget * 1_000_000_000L : 0L;
                    CascadeOutcome __o = rankParallelEnabled
                            ? rankParallel(cascadePool, rati, its, m.presentationName(), __deadline)
                            : rankSequential(rati, its, m.presentationName(), __deadline);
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
                    result = proveRanking(rati, its, m.presentationName()); via = "RaTI";
                    // Closed-world guaranteed-context proof: unconditional, RaTI-sound,
                    // on the method's call-site-meet start functor (the whole-program
                    // result for a method only a possibly-cyclic input kept UNKNOWN).
                    if (result != TerminationResult.TERMINATES) {
                        TerminationResult g = proveGuaranteedRanking(rati, its, m.presentationName());
                        if (g == TerminationResult.TERMINATES) { result = g; via = "RaTI"; kind = ProofKind.CLOSED_WORLD; }
                    }
                    if (result != TerminationResult.TERMINATES && irfAvailable) {
                        TerminationResult r = proveIrf(irf, its, m.presentationName(), true);
                        if (r == TerminationResult.TERMINATES) { result = r; via = "iRankFinder"; }
                    }
                    // Affine CLP(PL) backend (cTI), confined to its corroborated domain:
                    // taken only when the method's recursion stays non-negative, the
                    // class on which its level mapping is established. Outside it, the
                    // in-house provers' verdict stands.
                    boolean outsideAffineDomain = NegativeRecursionGuard.mayRecurseNegative(
                            its.its, its.entryByMethod.get(m.presentationName()));
                    if (result != TerminationResult.TERMINATES && !outsideAffineDomain) {
                        TerminationResult r = cti.prove(plFile, methodPredicate(m));
                        if (r == TerminationResult.TERMINATES) { result = r; via = "cTI"; }
                    }
                    // Conditional (acyclic-input) tier — in-house ranker first, then cTI.
                    if (result != TerminationResult.TERMINATES) {
                        String w = proveAcyclicRankingWhich(rati, its, m.presentationName(), 0L);
                        if (w != null) { result = TerminationResult.TERMINATES; via = "RaTI"; kind = ProofKind.ACYCLIC_INPUTS; proofDetail = w; }
                    }
                    if (result != TerminationResult.TERMINATES && !outsideAffineDomain
                            && proveAcyclicContext(cti, plFile, m)) {
                        result = TerminationResult.TERMINATES; via = "cTI"; kind = ProofKind.ACYCLIC_INPUTS;
                    }
                }
            }
            // Plan A — closed-world NUMERIC tier (report path). A method still UNKNOWN after
            // every backend may yet terminate because its in-program callers only ever pass
            // inputs under which its loop ranks (countdownPos(5/10): while(n!=0)n-- is unbounded
            // open-world but O(1) for n in [5,10]). Prove it from the synthetic guarded entry
            // via KoAT's control-flow refinement, which propagates the entry precondition as a
            // loop invariant; a FINITE bound is a sound closed-world termination proof. Holds at
            // every actual entry (the convex hull over the call sites), so it is CLOSED_WORLD —
            // never an open-world claim. Gated on reportKoat (the bound IS the proof).
            if (reportKoat != null && result != TerminationResult.TERMINATES) {
                ItsExporter.NumericEntry ne = numericByMethod.get(m.presentationName());
                if (ne != null) {
                    ComplexityResult nc = complexityForEntryCfr(reportKoat, its, ne.functor);
                    if (nc.isFinite()) {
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
                        TerminationResult rt = proveRatiFrom(rati, its, ne.functor, 0L);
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
                    && provesNonTerm(rati, its, m.presentationName());
            if (nonTerm) {
                // RaTI proved a recurrent set: show the verdict as NONTERMINATES outright,
                // not "UNKNOWN … ; proven" — the word UNKNOWN alone reads as "no result".
                System.out.printf("[BCTerm] %s : NONTERMINATES  (proven via RaTI recurrent set)%n",
                        m.displayName());
            } else {
                System.out.printf("[BCTerm] %s : %s  (%svia %s%s)%n",
                        m.displayName(), result,
                        qualifier, via,
                        reason != null ? "; " + reason : "");
            }
            if (report) reportFacts.add(classifyForReport(m, result, kind, nonTerm, its, proofDetail, reportKoat, numericWin, numericBound));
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
        } finally {
            cascadePool.shutdownNow();
            if (bottomUp) rati.setCutEntries(null);   // do not leak the cut into post-loop proofs
        }

        if (report) {
            System.out.println();   // separate from the [BCTerm] per-method lines above
            java.util.List<TerminationReport.Entry> reportEntries =
                    buildReportEntries(reportFacts, cycleOwnerBases, its, program);
            // -Dbcterm.reportJson emits the machine-readable form for a CI/deploy gate that
            // keys on the verdict; the prose report stays the default.
            if (Boolean.getBoolean("bcterm.reportJson"))
                System.out.print(TerminationReport.formatJson(
                        program.getName(), reportFacts.size(), reportEntries));
            else
                System.out.print(TerminationReport.format(
                        program.getName(), reportFacts.size(), reportEntries));
        }

        if (timePhases) {
            double __msProof = (System.nanoTime() - __tLoop0) / 1e6;
            System.err.printf("[timePhase] %.0f verdictLoop%n", __msProof);
            // Julia Fig.16-comparable split. PR = class loading; PA = preliminary analyses
            // (sharing+cyclicity+aliasing+typing, incl. the global cyclicity fixpoint); PL =
            // path-length ITS build (incl. the global return-summary fixpoint); proof = the
            // RaTI verdict loop. PA/PL are summed per-method WORK from the IN-PROCESS export
            // (a forked whole-jar export accumulates in the child, leaving these at 0).
            // export-other = the rest of itsExport that Julia has no equivalent for: the
            // context-sensitivity scaffolding (call contexts, guaranteed contexts, frame
            // sizing, fragment merge) AND the in-export RaTI clause-(6) divergent-drop
            // certification (which runs proofs DURING export, not in the verdict loop).
            double __paJ = fr.univreunion.bcterm.clp.ItsExporter.paMillis();
            double __plJ = fr.univreunion.bcterm.clp.ItsExporter.plMillis();
            System.err.printf("[timeJulia] PR=%.0f PA=%.0f PL=%.0f export-other=%.0f proof=%.0f ms%n",
                    __msLoad, __paJ, __plJ, Math.max(0.0, __msIts - __paJ - __plJ), __msProof);
        }
        if (!anyResult) {
            System.err.println("No methods matched"
                    + (methodFilter != null ? " '" + methodFilter + "'" : ""));
            System.exit(1);
        }

        printCoverage(program);

        // --- Complexity bounds (KoAT) on the same ITS ---
        // Suppressed when the grouped report is active: -Dbcterm.report already folds the
        // per-method bounds into its notes (see reportKoat), so the flat [KoAT] block here
        // would only duplicate them.
        if (complexity && !report) {
            System.out.println();
            if (!KoatProver.isAvailable()) {
                System.err.println("[BCTerm] koat2 not found — fetch it with: solvers/koat/fetch.sh");
            } else {
                KoatProver koat = new KoatProver();
                for (Method m : program.getMethods().values()) {
                    if (methodFilter != null && !m.getName().equals(methodFilter)) continue;
                    if (m.isUnsupported()) {
                        System.out.printf("[KoAT] %s : %s  (%s)%n", m.displayName(),
                                ComplexityResult.UNAVAILABLE, m.getUnsupportedReason());
                        continue;
                    }
                    ComplexityResult c = complexityOf(koat, its, m.presentationName());
                    System.out.printf("[KoAT] %s : %s%n", m.displayName(), c);
                }
            }
        }

        // --- Article-style report (cTI-based), per main-style entry method ---
        // Suppressed when the grouped RaTI report (-Dbcterm.report) is active: the cTI
        // engine is intra-procedural here and does not follow a call into a divergent
        // constructor / class initialiser (e.g. Init.n's `A.f = 13` triggers A.<clinit>'s
        // infinite loop), so it would print an unsound "All calls … terminate" directly
        // contradicting the sound grouped report. The grouped report supersedes it.
        if (backend != Backend.IRANKFINDER && !complexity && !report) {
            for (Method m : program.getMethods().values()) {
                if (methodFilter != null && !m.getName().equals(methodFilter)) continue;
                if (methodFilter == null && !isEntryMethod(m)) continue;
                if (m.isUnsupported()) continue;   // no report for an unmodelled body
                System.out.println();
                System.out.println("=== Termination report from entry " + m.getName() + " ===");
                System.out.print(TerminationReporter.report(program, plFile, cti, m.functorBase()));
            }
        }
    }

    /** Prints the method's reachable KoAT ITS (from its open-world entry), runs KoAT2 for a
     *  complexity bound. */
    private static ComplexityResult complexityOf(KoatProver koat,
            ItsExporter.Result its, String method) {
        if (its == null) return ComplexityResult.UNAVAILABLE;
        return complexityForEntry(koat, its, its.entryByMethod.get(method));
    }

    /** Runs KoAT2 on the sub-ITS reachable from the explicit start functor {@code entry}.
     *  Unlike {@link #complexityOf}, the caller chooses WHICH entry — the open-world entry
     *  for an unconditional proof, but the GUARANTEED (closed-world) or acyclic-input entry
     *  for a conditional one, where the open-world entry would be unbounded ({@code inf}). */
    private static ComplexityResult complexityForEntry(KoatProver koat,
            ItsExporter.Result its, String entry) {
        if (its == null || entry == null) return ComplexityResult.UNAVAILABLE;
        try {
            File f = File.createTempFile("bcterm-cx-", ".koat");
            Files.write(f.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            ComplexityResult c = koat.analyse(f);
            f.delete();
            return c;
        } catch (IOException e) {
            return ComplexityResult.UNAVAILABLE;
        }
    }

    /** As {@link #complexityForEntry}, but with KoAT's control-flow refinement ({@code --cfr pe})
     *  enabled — required for a closed-world numeric entry, whose guard must be propagated into
     *  the loop as an invariant for the bound to be finite (see {@link KoatProver#analyse(File, boolean)}). */
    private static ComplexityResult complexityForEntryCfr(KoatProver koat,
            ItsExporter.Result its, String entry) {
        if (its == null || entry == null) return ComplexityResult.UNAVAILABLE;
        try {
            File f = File.createTempFile("bcterm-cxn-", ".koat");
            Files.write(f.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            ComplexityResult c = koat.analyse(f, true);
            f.delete();
            return c;
        } catch (IOException e) {
            return ComplexityResult.UNAVAILABLE;
        }
    }

    /** The asymptotic complexity class ({@code "O(n)"}) for a TERMINATING method, rendered
     *  into its report note, or null when complexity is off ({@code koat == null}), KoAT
     *  proves no finite bound, or there is no entry. The entry chosen matches the proof:
     *  the guaranteed/acyclic start functor for a conditional proof (the one actually
     *  bounded), the open-world entry otherwise. */
    private static String reportBigO(KoatProver koat, ItsExporter.Result its,
            Method m, ProofKind kind, String proofDetail) {
        if (koat == null) return null;
        String name = m.presentationName();
        String entry;
        if (kind == ProofKind.CLOSED_WORLD) {
            entry = its.guaranteedEntryByMethod.get(name);
            if (entry == null) entry = its.entryByMethod.get(name);
        } else if (kind == ProofKind.ACYCLIC_INPUTS) {
            entry = proofDetail != null ? proofDetail : its.entryByMethod.get(name);
        } else {
            entry = its.entryByMethod.get(name);
        }
        ComplexityResult c = complexityForEntry(koat, its, entry);
        return c.isFinite() ? c.bigO() : null;
    }

    /**
     * T0 measurement: report how many methods terminate trivially because their entry
     * location cannot reach any control cycle in the complete inter-procedural ITS.
     * Each is a RaTI spawn the acyclic-skip can drop (its current ROI).
     */
    private static void reportAcyclicStats(IntegerTransitionSystem its,
            Map<String, String> entryByMethod, String methodFilter) {
        Set<String> reachesCycle = ItsReachability.locationsReachingCycle(its);
        int total = 0, trivial = 0;
        java.util.List<String> trivialNames = new java.util.ArrayList<String>();
        java.util.List<String> cyclicNames = new java.util.ArrayList<String>();
        for (Map.Entry<String, String> e : entryByMethod.entrySet()) {
            if (methodFilter != null && !e.getKey().contains(methodFilter)) continue;
            total++;
            String entry = e.getValue();
            if (entry == null || !reachesCycle.contains(entry)) {
                trivial++;
                trivialNames.add(e.getKey());
            } else {
                cyclicNames.add(e.getKey());
            }
        }
        System.out.printf("[BCTerm] acyclic-trivial methods: %d / %d (%.1f%%) — "
                + "each is a RaTI spawn skippable by the T0 acyclic-skip%n",
                trivial, total, total == 0 ? 0.0 : 100.0 * trivial / total);
        System.out.println("[BCTerm] cyclic (need a ranking proof): " + cyclicNames.size());
        if (System.getProperty("bcterm.acyclicList") != null) {
            for (String n : trivialNames) System.out.println("  trivial : " + n);
            for (String n : cyclicNames) System.out.println("  cyclic  : " + n);
        }
    }

    /** Runs RaTI on the KoAT sub-system reachable from the method's ITS entry. */
    private static TerminationResult proveRanking(RatiProver rati,
            ItsExporter.Result its, String method) {
        return proveRanking(rati, its, method, 0L);
    }

    private static TerminationResult proveRanking(RatiProver rati,
            ItsExporter.Result its, String method, long deadlineNanos) {
        if (its == null) return TerminationResult.UNKNOWN;
        return proveRatiFrom(rati, its, its.entryByMethod.get(method), deadlineNanos);
    }

    /**
     * Probes the method's acyclic-input context specialisations ({@code <entry>__nc…}):
     * each is a separate KoAT sub-system (its own start functor) carrying the strict
     * path-length decrease the default (possibly-cyclic) context lacks, so a recursive
     * list traversal ranks there. Emits one KoAT file per context and runs RaTI on it,
     * returning TERMINATES as soon as one proves — the conditional (acyclic-inputs)
     * whole-program result.
     */
    /**
     * Under what assumption a TERMINATES verdict holds — the three tiers answer DIFFERENT
     * questions, and merging them into a bare TERMINATES is a soundness hazard for an
     * exposed entry point (cf. closed_world_reporting_semantics):
     * <ul>
     *   <li>{@code UNCONDITIONAL} — tier 1, the default (worst-case) entry: terminates for
     *       EVERY input, safe to expose as an endpoint.</li>
     *   <li>{@code CLOSED_WORLD} — tier 2, the call-site-meet guaranteed context: terminates
     *       only because the in-program callers satisfy the meet (e.g. {@code gcd(48,36)}
     *       passes positive args). It is the whole-program result, NOT a guarantee for an
     *       arbitrary caller — a method whose open-world behaviour diverges (gcd on a
     *       negative arg, iter on a cyclic list) lands here. Reported "closed-world".</li>
     *   <li>{@code ACYCLIC_INPUTS} — tier 3, an acyclic-input specialisation: a speculative
     *       refinement, valid only where the data structure is acyclic. Reported
     *       "acyclic inputs".</li>
     * </ul>
     */
    enum ProofKind { UNCONDITIONAL, CLOSED_WORLD, ACYCLIC_INPUTS }

    /** The verdict, the assumption under which it holds (see {@link ProofKind}), and — for a
     *  conditional (acyclic-input) win — the ITS start functor that proved, whose
     *  {@link ClpPlContext} suffix names the precondition (which arguments must be acyclic /
     *  disjoint). {@code detail} is null for the unconditional and closed-world tiers (the
     *  closed-world precondition is read from {@code guaranteedEntryByMethod} in the report). */
    private static final class CascadeOutcome {
        final TerminationResult result;
        final ProofKind kind;
        final String detail;
        private CascadeOutcome(TerminationResult result, ProofKind kind, String detail) {
            this.result = result;
            this.kind = kind;
            this.detail = detail;
        }
        static CascadeOutcome unconditional() { return new CascadeOutcome(TerminationResult.TERMINATES, ProofKind.UNCONDITIONAL, null); }
        static CascadeOutcome closedWorld()   { return new CascadeOutcome(TerminationResult.TERMINATES, ProofKind.CLOSED_WORLD, null); }
        static CascadeOutcome conditional(String winningEntry) { return new CascadeOutcome(TerminationResult.TERMINATES, ProofKind.ACYCLIC_INPUTS, winningEntry); }
        static CascadeOutcome unknown()       { return new CascadeOutcome(TerminationResult.UNKNOWN, ProofKind.UNCONDITIONAL, null); }
    }

    /**
     * Runs the three RaTI ranking tiers CONCURRENTLY and selects the strongest successful
     * verdict, with precedence IDENTICAL to the former sequential cascade: an unconditional
     * proof — tier&nbsp;1 (default entry) or tier&nbsp;2 (closed-world guaranteed context) —
     * outranks the conditional acyclic-input proof (tier&nbsp;3). The choice is by PRIORITY,
     * not first-to-finish, so the verdict is byte-for-byte what the sequential cascade gave;
     * only the wall-clock changes from {@code t1+t2+t3} to {@code max(t1,t2,t3)}. A tier&nbsp;1
     * win short-circuits — the lower tiers are cancelled (their RaTI children killed) — so a
     * fast unconditional proof is never slowed to the slowest tier's pace. UNKNOWN on
     * infrastructure error, exactly as the sequential default did.
     *
     * <p>HEAD-START: tier 1 is given a brief solo window ({@code bcterm.rankGraceMs}, 700ms)
     * before the lower tiers are spawned. An easy method proves (or fails) within it, so the
     * tier-2 / tier-3 RaTI children are never launched — they would only steal CPU from a fast
     * tier-1 win and double a sub-second proof's wall-clock (measured on the small Julia
     * programs). Only a tier 1 still running after the grace — a genuinely hard method — pays
     * the concurrent fan-out, where {@code max(t1,t2,t3)} beats the sequential sum.
     */
    private static CascadeOutcome rankParallel(ExecutorService pool, RatiProver rati,
            ItsExporter.Result its, String name, long deadlineNanos) {
        Future<TerminationResult> f1 = pool.submit(() -> proveRanking(rati, its, name, deadlineNanos));
        // Solo window for tier 1: return its verdict if it finishes fast; otherwise null and
        // we fan out. The grace returns early the instant f1 completes (it is a max wait).
        long graceMs = Long.getLong("bcterm.rankGraceMs", 700L);
        TerminationResult r1 = awaitUpTo(f1, graceMs);
        if (r1 == TerminationResult.TERMINATES) { f1.cancel(true); return CascadeOutcome.unconditional(); }
        if (r1 != null) {
            // Tier 1 CONCLUDED (UNKNOWN) within the grace ⇒ a cheap method on a small ITS: its
            // lower tiers will be cheap too, and spawning concurrent RaTI children for them only
            // adds fork overhead that doubles a sub-second proof. Run them SEQUENTIALLY — the
            // adaptive rule parallelises only methods proven hard (tier 1 still running below).
            if (proveGuaranteedRanking(rati, its, name, deadlineNanos) == TerminationResult.TERMINATES) return CascadeOutcome.closedWorld();
            String wseq = proveAcyclicRankingWhich(rati, its, name, deadlineNanos);
            if (wseq != null) return CascadeOutcome.conditional(wseq);
            return CascadeOutcome.unknown();
        }

        // Tier 1 is still running past the grace ⇒ a hard method. Fan out the lower tiers to run
        // CONCURRENTLY with it. Tier 2 is the closed-world guaranteed context (whole-program, not
        // open-world unconditional — see ProofKind.CLOSED_WORLD); tier 3
        // is the search over the acyclic-input specialisations — sequentially the worst blow-up
        // (N locations x ratiTimeout, e.g. 120s), so every specialisation is its own concurrent
        // task on the SAME pool. No nested-pool wait (the verdict-loop thread blocks on futures
        // but is not a pool worker — deadlock-free). Verdict unchanged: sequential tier 3 ranked
        // iff SOME specialisation ranks, exactly "any f3 wins" here.
        Future<TerminationResult> f2 = pool.submit(() -> proveGuaranteedRanking(rati, its, name, deadlineNanos));
        java.util.List<Future<TerminationResult>> f3 = new java.util.ArrayList<Future<TerminationResult>>();
        java.util.List<String> f3specs = new java.util.ArrayList<String>();
        for (final String spec : acyclicSpecEntries(its, name)) {
            f3.add(pool.submit(() -> proveRatiFrom(rati, its, spec, deadlineNanos)));
            f3specs.add(spec);
        }
        try {
            if (await(f1) == TerminationResult.TERMINATES) return CascadeOutcome.unconditional();
            if (await(f2) == TerminationResult.TERMINATES) return CascadeOutcome.closedWorld();
            // A conditional (tier-3) verdict is valid only now that both unconditional tiers
            // have concluded UNKNOWN — preserving the sequential precedence exactly. The
            // winning specialisation's functor names the precondition for the report.
            for (int i = 0; i < f3.size(); i++) {
                if (await(f3.get(i)) == TerminationResult.TERMINATES)
                    return CascadeOutcome.conditional(f3specs.get(i));
            }
            return CascadeOutcome.unknown();
        } finally {
            f1.cancel(true); f2.cancel(true);
            for (Future<TerminationResult> f : f3) f.cancel(true);
        }
    }

    /** Sequential ranking cascade (kill-switch {@code -Dbcterm.rankParallel=false}): the
     *  former tier-1 → tier-2 → tier-3 order, kept for A/B verification that the parallel
     *  cascade returns identical verdicts. Same precedence as {@link #rankParallel}. */
    private static CascadeOutcome rankSequential(RatiProver rati, ItsExporter.Result its,
            String name, long deadlineNanos) {
        if (!TIME_SCT) return rankSequentialImpl(rati, its, name, deadlineNanos);
        long __t = System.nanoTime();
        try { return rankSequentialImpl(rati, its, name, deadlineNanos); }
        finally { CASCADE_NS.addAndGet(System.nanoTime() - __t); CASCADE_N.incrementAndGet(); }
    }

    private static CascadeOutcome rankSequentialImpl(RatiProver rati, ItsExporter.Result its,
            String name, long deadlineNanos) {
        if (proveRanking(rati, its, name, deadlineNanos) == TerminationResult.TERMINATES) return CascadeOutcome.unconditional();
        if (proveGuaranteedRanking(rati, its, name, deadlineNanos) == TerminationResult.TERMINATES) return CascadeOutcome.closedWorld();
        String w = proveAcyclicRankingWhich(rati, its, name, deadlineNanos);
        if (w != null) return CascadeOutcome.conditional(w);
        return CascadeOutcome.unknown();
    }

    /** The acyclic-input specialisation entry locations of {@code method} ({@code entry__*}),
     *  each a candidate tier-3 sub-proof (see rankParallel / proveAcyclicRankingWhich). */
    private static java.util.List<String> acyclicSpecEntries(ItsExporter.Result its, String method) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (its == null) return out;
        String defaultEntry = its.entryByMethod.get(method);
        if (defaultEntry == null) return out;
        String prefix = defaultEntry + "__";
        for (ItsLocation l : its.its.locations()) {
            if (l.name().startsWith(prefix)) out.add(l.name());
        }
        return out;
    }

    // =========================================================================
    // Grouped termination report (-Dbcterm.report) — see TerminationReport
    // =========================================================================

    /** One method's report-relevant verdict, collected DURING the verdict loop. The note
     *  for the ALWAYS / CLOSED_WORLD / unsupported cases is final here; the NEVER and
     *  MIGHT_NOT notes are resolved AFTER the loop ({@link #buildReportEntries}), because
     *  "inherits from X" needs the whole-program call graph and every method's verdict,
     *  which are not all known while the loop is still running (the proof order is not
     *  guaranteed callees-first when {@code -Dbcterm.bottomUpSummary} is off). */
    private static final class ReportFact {
        final Method method;
        final TerminationReport.Bucket bucket;
        final String note;   // final note, or null when resolved post-loop (NEVER / MIGHT_NOT)
        ReportFact(Method method, TerminationReport.Bucket bucket, String note) {
            this.method = method; this.bucket = bucket; this.note = note;
        }
    }

    /** Sorts one method's verdict into a report bucket. A TERMINATES verdict is bucketed
     *  by its {@link ProofKind}; an UNKNOWN one is probed for proven non-termination
     *  (NEVER) versus merely-unproven (MIGHT_NOT). The NEVER/MIGHT_NOT note is left null
     *  here and filled in by {@link #buildReportEntries}. Pure presentation — it changes
     *  no verdict and runs only under {@code -Dbcterm.report}. */
    private static ReportFact classifyForReport(Method m, TerminationResult result,
            ProofKind kind, boolean nonTerm, ItsExporter.Result its, String proofDetail,
            KoatProver koat, ItsExporter.NumericEntry numericWin, ComplexityResult numericBound) {
        if (result == TerminationResult.TERMINATES) {
            // Optional worst-case complexity class ("O(n)"), appended to the note when
            // --complexity accompanies -Dbcterm.report and KoAT proves a finite bound. A
            // numeric closed-world win already carries its (CFR) bound — reuse it directly.
            String bigO = numericWin != null
                    ? (numericBound != null && numericBound.isFinite() ? numericBound.bigO() : null)
                    : reportBigO(koat, its, m, kind, proofDetail);
            if (kind == ProofKind.CLOSED_WORLD) {
                // The closed-world precondition combines the structural guaranteed context (which
                // arguments the callers keep acyclic / disjoint, decoded from the start functor)
                // and, for a Plan A win, the NUMERIC precondition (the call-site path-length hull,
                // e.g. n >= 5). Either may be absent; the generic phrasing is the last resort.
                String structPre = structuralPrecondition(its.guaranteedEntryByMethod.get(m.presentationName()), m);
                // Prefer the per-variable bounding box ("step >= 1, i = 0, n <= 100") over the
                // exact affine hull ("n + 50*step - 150 = 0") — same fact for the reader (box ⊇
                // hull, sound as "bounded by callers"), but one exploitable bound per argument.
                // Fall back to the exact hull when the box is empty (⊤ on every input).
                String numPre = numericWin != null
                        ? numericPrecondLabel(m, numericWin.boxConstraints != null
                                && !numericWin.boxConstraints.isEmpty()
                                ? numericWin.boxConstraints : numericWin.liConstraints)
                        : null;
                String pre = joinPreconditions(structPre, numPre);
                // A numeric win WITHOUT a finite bound (numericBound null) is a termination-only
                // proof: the callers' input domain makes the loop rank, but the cost is unbounded
                // there (e.g. subtractive gcd for a>=1,b>=1). Phrase it as a bare precondition —
                // "requires <pre>", parallel to the structural acyclic case — never "bounded by",
                // which would falsely imply a finite cost. A finite bound keeps "bounded by callers".
                boolean numericTerminationOnly =
                        numericWin != null && (numericBound == null || !numericBound.isFinite());
                String head = numericTerminationOnly
                        ? (pre != null ? "requires " + pre : "requires callers' domain")
                        : (pre != null ? "bounded by callers: " + pre : "bounded by callers");
                return new ReportFact(m, TerminationReport.Bucket.CLOSED_WORLD,
                        withBigO(head, bigO));
            }
            if (kind == ProofKind.ACYCLIC_INPUTS) {
                String pre = structuralPrecondition(proofDetail, m);
                return new ReportFact(m, TerminationReport.Bucket.CLOSED_WORLD,
                        withBigO(pre != null ? "requires " + pre : "acyclic inputs", bigO));
            }
            return new ReportFact(m, TerminationReport.Bucket.ALWAYS, bigO);
        }
        return new ReportFact(m,
                nonTerm ? TerminationReport.Bucket.NEVER : TerminationReport.Bucket.MIGHT_NOT, null);
    }

    /** Appends the asymptotic complexity class to a precondition note ({@code "… ; O(n)"}),
     *  or returns the note unchanged when no bound was proved. */
    private static String withBigO(String note, String bigO) {
        return bigO == null ? note : note + "; " + bigO;
    }

    /** Decodes the {@link ClpPlContext} suffix baked into an ITS start functor
     *  ({@code …__nc_l0__sj_0_1}) into a human-readable precondition: which argument locals
     *  the proof assumed acyclic and which pairs disjoint, rendered via {@link #argLabel}
     *  ({@code this} for an instance method's receiver, {@code arg0…} for the formals).
     *  Returns e.g. {@code "this acyclic; this,arg0 disjoint"}, or null when the functor
     *  carries no such suffix (an unconditional / unrefined context). */
    private static String structuralPrecondition(String functor, Method m) {
        if (functor == null) return null;
        int nc = functor.indexOf("__nc");
        int sj = functor.indexOf("__sj");
        int start = nc < 0 ? sj : (sj < 0 ? nc : Math.min(nc, sj));
        if (start < 0) return null;
        // Acyclicity/disjointness are meaningful only for REFERENCE inputs; the guaranteed
        // context marks primitive (int) slots non-cyclic/disjoint vacuously, so filter those
        // out — "arg0 acyclic" reads as a real constraint when arg0 is in fact an int.
        java.util.Set<Integer> refs = new java.util.HashSet<Integer>(
                fr.univreunion.bcterm.clp.ClpPlExporter.referenceInputLocals(m));
        java.util.List<String> parts = new java.util.ArrayList<String>();
        for (String seg : functor.substring(start).split("__")) {
            if (seg.startsWith("nc")) {
                java.util.List<String> args = new java.util.ArrayList<String>();
                for (String tok : seg.substring(2).split("_l"))
                    if (!tok.isEmpty() && refs.contains(Integer.valueOf(Integer.parseInt(tok))))
                        args.add(argLabel(m, Integer.parseInt(tok)));
                if (!args.isEmpty()) parts.add(String.join(", ", args) + " acyclic");
            } else if (seg.startsWith("sj")) {
                String[] nums = seg.substring(2).split("_");
                java.util.List<String> idx = new java.util.ArrayList<String>();
                for (String n : nums) if (!n.isEmpty()) idx.add(n);
                for (int i = 0; i + 1 < idx.size(); i += 2) {
                    int a = Integer.parseInt(idx.get(i)), b = Integer.parseInt(idx.get(i + 1));
                    if (refs.contains(Integer.valueOf(a)) && refs.contains(Integer.valueOf(b)))
                        parts.add(argLabel(m, a) + "," + argLabel(m, b) + " disjoint");
                }
            }
        }
        return parts.isEmpty() ? null : String.join("; ", parts);
    }

    /** Labels argument local {@code i} of a method for the report. The receiver (local 0 of an
     *  instance method) is {@code this}; its remaining locals are the formal parameters, numbered
     *  from {@code arg0}. A static method — or one whose access flags are unknown, so we cannot
     *  tell — has no receiver, so local {@code i} is simply {@code arg<i>} (positional by slot). */
    private static String argLabel(int local, boolean instanceMethod) {
        if (!instanceMethod) return "arg" + local;
        return local == 0 ? "this" : "arg" + (local - 1);
    }

    /** As {@link #argLabel(int, boolean)}, but prefers the method's SOURCE parameter name
     *  when one is available (a {@code -g}/{@code -parameters} class read under
     *  {@code -Dbcterm.report}) — so a precondition reads {@code n >= 1} rather than the
     *  positional {@code arg0 >= 1}. Falls back to the positional label otherwise. */
    private static String argLabel(Method m, int local) {
        String src = m.paramName(local);
        if (src != null) return src;
        boolean instance = m.getAccessFlags() >= 0 && !m.isStatic();
        return argLabel(local, instance);
    }

    /** Joins a structural and a numeric precondition into one note ({@code "a; b"}), dropping
     *  whichever is absent; null when both are. */
    private static String joinPreconditions(String structural, String numeric) {
        boolean s = structural != null && !structural.isEmpty();
        boolean n = numeric != null && !numeric.isEmpty();
        if (s && n) return structural + "; " + numeric;
        if (s) return structural;
        return n ? numeric : null;
    }

    /** Renders a Plan A numeric precondition (the {@code LI*}-form call-site hull constraints)
     *  with the method's argument labels — so {@code "LI0 - 5 >= 0"} reads {@code "n >= 5"}
     *  ({@code n} the source name when available, else {@code arg0}). Each constraint is
     *  normalised to {@code <name> <op> <value>} for the common single-argument bound; a
     *  multi-term constraint keeps its affine form with the names substituted. */
    private static String numericPrecondLabel(Method m, java.util.List<String> liForm) {
        if (liForm == null || liForm.isEmpty()) return null;
        java.util.List<String> parts = new java.util.ArrayList<String>();
        for (String c : liForm) parts.add(substituteLiLabels(prettifyAffine(c), m));
        return parts.isEmpty() ? null : String.join(", ", parts);
    }

    /** Normalises the common single-variable affine constraints PolyToClp emits into a natural
     *  {@code VAR op value} form (still over {@code LIk}); returns the input unchanged otherwise. */
    private static String prettifyAffine(String s) {
        java.util.regex.Matcher mm;
        mm = java.util.regex.Pattern.compile("^(LI\\d+) - (\\d+) >= 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " >= " + mm.group(2);
        mm = java.util.regex.Pattern.compile("^(LI\\d+) - (\\d+) <= 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " <= " + mm.group(2);
        mm = java.util.regex.Pattern.compile("^-(LI\\d+) \\+ (\\d+) >= 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " <= " + mm.group(2);
        mm = java.util.regex.Pattern.compile("^(LI\\d+) - (\\d+) > 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " > " + mm.group(2);
        mm = java.util.regex.Pattern.compile("^-(LI\\d+) \\+ (\\d+) > 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " < " + mm.group(2);
        mm = java.util.regex.Pattern.compile("^(LI\\d+) - (\\d+) = 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " = " + mm.group(2);
        mm = java.util.regex.Pattern.compile("^(LI\\d+) \\+ (\\d+) = 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " = -" + mm.group(2);
        mm = java.util.regex.Pattern.compile("^(LI\\d+) (>=|>|=) 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " " + mm.group(2) + " 0";
        return s;
    }

    /** Replaces each {@code LIk} token with its argument label ({@code this}/source name/{@code argN}). */
    private static String substituteLiLabels(String s, Method m) {
        java.util.regex.Matcher mm = java.util.regex.Pattern.compile("LI(\\d+)").matcher(s);
        StringBuffer sb = new StringBuffer();
        while (mm.find()) {
            mm.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(
                    argLabel(m, Integer.parseInt(mm.group(1)))));
        }
        mm.appendTail(sb);
        return sb.toString();
    }

    /** Second pass: turns the collected {@link ReportFact}s into rendered report entries,
     *  resolving the cause note for the NEVER and MIGHT_NOT buckets now that every method's
     *  verdict is known. A NEVER method that OWNS an on-cycle location {@code [introduces]}
     *  the divergence; otherwise it {@code [inherits from X]} the nearest non-terminating
     *  callee X (named by its display signature). MIGHT_NOT keeps the coarser "own loop" /
     *  "calls a method that might not terminate" cause. */
    private static java.util.List<TerminationReport.Entry> buildReportEntries(
            java.util.List<ReportFact> facts, Set<String> cycleOwnerBases,
            ItsExporter.Result its, Program program) {
        Map<String, Set<String>> callees = directCallees(its, program);
        Set<String> neverMethods = new java.util.HashSet<String>();
        Set<String> mightNotMethods = new java.util.HashSet<String>();
        Set<String> closedWorldMethods = new java.util.HashSet<String>();
        for (ReportFact f : facts) {
            if (f.bucket == TerminationReport.Bucket.NEVER)
                neverMethods.add(f.method.presentationName());
            else if (f.bucket == TerminationReport.Bucket.MIGHT_NOT)
                mightNotMethods.add(f.method.presentationName());
            else if (f.bucket == TerminationReport.Bucket.CLOSED_WORLD)
                closedWorldMethods.add(f.method.presentationName());
        }
        Map<String, Method> byName = new java.util.HashMap<String, Method>();
        for (Method m : program.getMethods().values()) byName.put(m.presentationName(), m);

        // Stable presentation order WITHIN each bucket: declaring class, then method name,
        // then signature — so a reader scans by class, independent of the proof order.
        java.util.List<ReportFact> ordered = new java.util.ArrayList<ReportFact>(facts);
        ordered.sort(java.util.Comparator
                .comparing((ReportFact f) -> f.method.getDeclaringClass())
                .thenComparing(f -> f.method.getName())
                .thenComparing(f -> f.method.getSignature()));

        java.util.List<TerminationReport.Entry> out =
                new java.util.ArrayList<TerminationReport.Entry>(facts.size());
        for (ReportFact f : ordered) {
            String note = f.note;
            if (f.bucket == TerminationReport.Bucket.NEVER) {
                note = cycleOwnerBases.contains(f.method.functorBase())
                        ? "introduces"
                        : inheritedFrom(f.method, callees, neverMethods, byName);
            } else if (f.bucket == TerminationReport.Bucket.MIGHT_NOT && note == null) {
                note = cycleOwnerBases.contains(f.method.functorBase())
                        ? "own loop"
                        : mightNotCause(f.method, callees, neverMethods, mightNotMethods,
                                closedWorldMethods, byName);
            }
            out.add(new TerminationReport.Entry(reportSignature(f.method), f.bucket, note));
        }
        return out;
    }

    /** A method's report signature: {@code visibility [static] Class.name(params):ret}
     *  (e.g. {@code public static Init.main(String[]):void}), so a non-terminating line is
     *  attributable to a concrete declaration. */
    private static String reportSignature(Method m) {
        StringBuilder sb = new StringBuilder();
        String vis = m.visibility();
        if (!vis.isEmpty()) sb.append(vis).append(' ');
        if (m.isStatic()) sb.append("static ");
        return sb.append(displaySig(m)).toString();
    }

    /** A method's display signature, dropping the redundant {@code :void} return type on a
     *  constructor or static initialiser ({@code A.<init>()}, {@code A.<clinit>()}), which
     *  has no return type in Java source. Every other method keeps its return type. */
    private static String displaySig(Method m) {
        String d = m.displayName();
        String n = m.getName();
        if (("<init>".equals(n) || "<clinit>".equals(n)) && d.endsWith(":void"))
            d = d.substring(0, d.length() - ":void".length());
        return d;
    }

    /** Names the nearest non-terminating callee a NEVER method inherits its divergence from,
     *  as {@code "inherits from <displaySignature>"}. A breadth-first walk of the call graph
     *  returns the closest method in {@code neverMethods} (the direct callee when there is
     *  one), so {@code main} reports the loop-free callee it actually calls, not the deep
     *  loop owner. Among equally-near non-terminating callees an EXPLICIT call is preferred
     *  over a {@code <clinit>} class-initialiser (which the JVM triggers implicitly on first
     *  use rather than the method invoking it), so {@code m} that does {@code new A()} is
     *  reported as inheriting from {@code A.<init>}, not the static initialiser its
     *  construction happens to trigger. Falls back to a generic phrasing if no
     *  non-terminating callee is reachable. */
    private static String inheritedFrom(Method m, Map<String, Set<String>> callees,
            Set<String> neverMethods, Map<String, Method> byName) {
        String hit = nearestCallee(m, callees, neverMethods, byName);
        if (hit == null) return "inherits from a non-terminating callee";
        Method cm = byName.get(hit);
        return "inherits from " + (cm != null ? displaySig(cm) : hit);
    }

    /** Names the offending callee that makes an (own-loop-free) MIGHT_NOT method unproven:
     *  the nearest callee that is itself NEVER ({@code "calls non-terminating X"}, a proven
     *  divergence) or MIGHT_NOT ({@code "calls X, which might not terminate"}, merely
     *  unproven). Failing that, a method can be left unproven purely because it calls a
     *  CLOSED_WORLD callee — one proved terminating only as the program calls it: the caller's
     *  own proof uses that callee's open-world (unbounded) summary, so it does not rank. That
     *  is a computed fact (the callee IS closed-world; this method DOES reach it), reported as
     *  {@code "calls X, which terminates only as called"} — honest and specific, unlike the
     *  generic fallback it replaces. The suspect (may genuinely diverge) is a stronger cause,
     *  so it is preferred; the generic phrasing remains only when nothing is attributable. */
    private static String mightNotCause(Method m, Map<String, Set<String>> callees,
            Set<String> neverMethods, Set<String> mightNotMethods,
            Set<String> closedWorldMethods, Map<String, Method> byName) {
        Set<String> suspects = new java.util.HashSet<String>(neverMethods);
        suspects.addAll(mightNotMethods);
        suspects.remove(m.presentationName());
        String hit = nearestCallee(m, callees, suspects, byName);
        if (hit != null) {
            Method cm = byName.get(hit);
            String label = cm != null ? displaySig(cm) : hit;
            return neverMethods.contains(hit)
                    ? "calls non-terminating " + label
                    : "calls " + label + ", which might not terminate";
        }
        String cw = nearestCallee(m, callees, closedWorldMethods, byName);
        if (cw != null) {
            Method cm = byName.get(cw);
            return "calls " + (cm != null ? displaySig(cm) : cw)
                    + ", which terminates only as called";
        }
        return "calls a method that might not terminate";
    }

    /** Breadth-first walk of the call graph from {@code m}'s callees, returning the nearest
     *  callee (by {@code presentationName}) contained in {@code target}, or null if none is
     *  reachable. Among equally-near hits an EXPLICIT call is preferred over an implicitly
     *  triggered {@code <clinit>} class-initialiser — so a method that does {@code new A()}
     *  is attributed to {@code A.<init>}, not the static initialiser its construction triggers. */
    private static String nearestCallee(Method m, Map<String, Set<String>> callees,
            Set<String> target, Map<String, Method> byName) {
        java.util.Deque<String> queue = new java.util.ArrayDeque<String>();
        Set<String> seen = new java.util.HashSet<String>();
        String self = m.presentationName();
        queue.add(self); seen.add(self);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            String clinitFallback = null;
            for (String callee : callees.getOrDefault(cur, java.util.Collections.<String>emptySet())) {
                if (target.contains(callee)) {
                    Method cm = byName.get(callee);
                    if (cm != null && "<clinit>".equals(cm.getName())) {
                        if (clinitFallback == null) clinitFallback = callee;  // implicit trigger: defer
                    } else {
                        return callee;                                        // explicit call: prefer
                    }
                }
            }
            if (clinitFallback != null) return clinitFallback;
            for (String callee : callees.getOrDefault(cur, java.util.Collections.<String>emptySet()))
                if (seen.add(callee)) queue.add(callee);
        }
        return null;
    }

    /** Direct caller→callee map (by {@code presentationName}) read off the whole-program
     *  ITS: a transition whose endpoints belong to different methods is a call edge. Unlike
     *  {@code BottomUpCallOrder}, ownership is the location's own block-functor base
     *  (longest-match, via {@link #ownerByLocation}), NOT {@code ItsExporter.methodByLocation}
     *  — the latter attributes a call-site-specialised callee block (e.g. {@code b_A_init_…__nc})
     *  to the CALLER it was inlined into, which would collapse every call edge onto whichever
     *  callee block carries no specialisation tag (the same hazard the cycle-owner set avoids).
     *  The functor base names the real owner regardless of the inlining site. */
    private static Map<String, Set<String>> directCallees(ItsExporter.Result its, Program program) {
        Map<String, String> owner = ownerByLocation(its, program);
        Map<String, Set<String>> succ = new java.util.HashMap<String, Set<String>>();
        for (fr.univreunion.bcterm.its.ItsTransition t : its.its.transitions()) {
            String caller = owner.get(t.source().name());
            String callee = owner.get(t.target().name());
            if (caller == null || callee == null || caller.equals(callee)) continue;
            succ.computeIfAbsent(caller, k -> new java.util.LinkedHashSet<String>()).add(callee);
        }
        return succ;
    }

    /** Maps each ITS location to the {@code presentationName} of the method whose block
     *  functor base owns it (longest match, like {@link #cycleOwnerBases}) — the call-site
     *  specialisation tag is ignored, so an inlined callee block resolves to the callee, not
     *  the caller it was inlined into. */
    private static Map<String, String> ownerByLocation(ItsExporter.Result its, Program program) {
        java.util.List<Method> methods = new java.util.ArrayList<Method>(program.getMethods().values());
        Map<String, String> owner = new java.util.HashMap<String, String>();
        for (ItsLocation l : its.its.locations()) {
            String loc = l.name();
            Method best = null;
            for (Method m : methods) {
                String base = m.functorBase();
                if ((best == null || base.length() > best.functorBase().length())
                        && locationBelongsTo(loc, base))
                    best = m;
            }
            if (best != null) owner.put(loc, best.presentationName());
        }
        return owner;
    }

    /** Method functor bases that OWN an on-cycle location. For each such location, the owning
     *  base is the longest method functor base it {@code b_<base>_…}/{@code m_<base>}-matches
     *  (longest wins, disambiguating e.g. {@code main} vs {@code main_term}) — the location's
     *  intrinsic owner, independent of any call-site specialisation tag. */
    private static Set<String> cycleOwnerBases(Set<String> onCycle, Program program) {
        java.util.List<String> bases = new java.util.ArrayList<String>();
        for (Method m : program.getMethods().values()) bases.add(m.functorBase());
        Set<String> owners = new java.util.HashSet<String>();
        for (String loc : onCycle) {
            String best = null;
            for (String base : bases) {
                if ((best == null || base.length() > best.length()) && locationBelongsTo(loc, base))
                    best = base;
            }
            if (best != null) owners.add(best);
        }
        return owners;
    }

    /** Whether ITS location {@code loc} is a block/entry of the method whose functor base is
     *  {@code base} (mirrors {@code TerminationReporter.belongsTo}). */
    private static boolean locationBelongsTo(String loc, String base) {
        return loc.equals("m_" + base)
                || loc.startsWith("m_" + base + "__")
                || loc.startsWith("b_" + base + "_");
    }

    /** Asks RaTI to PROVE the method's open-world ITS non-terminating (recurrent set, exit
     *  3). Used only to split the report's NEVER bucket from MIGHT_NOT; never changes the
     *  emitted verdict. Best-effort: any failure returns false (stay in MIGHT_NOT). */
    private static boolean provesNonTerm(RatiProver rati, ItsExporter.Result its, String name) {
        try {
            String entry = its.entryByMethod.get(name);
            if (entry == null) return false;
            File tmp = File.createTempFile("bcterm_nt_", ".koat");
            try {
                Files.write(tmp.toPath(),
                        KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
                return rati.provesNonTermination(tmp);
            } finally {
                tmp.delete();
            }
        } catch (Exception e) {
            return false;
        }
    }

    /** Waits at most {@code ms} for a tier's verdict: the result if it completes in time,
     *  or {@code null} if it is still running (leaving the future running for the caller to
     *  await later). Cancellation/interruption/failure map to UNKNOWN, as {@link #await}. */
    private static TerminationResult awaitUpTo(Future<TerminationResult> f, long ms) {
        try {
            return f.get(ms, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException te) {
            return null;
        } catch (CancellationException ce) {
            return TerminationResult.UNKNOWN;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return TerminationResult.UNKNOWN;
        } catch (ExecutionException ee) {
            return TerminationResult.UNKNOWN;
        }
    }

    /** Blocks for a tier's verdict, mapping cancellation/interruption/failure to UNKNOWN. */
    private static TerminationResult await(Future<TerminationResult> f) {
        try {
            return f.get();
        } catch (CancellationException ce) {
            return TerminationResult.UNKNOWN;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return TerminationResult.UNKNOWN;
        } catch (ExecutionException ee) {
            return TerminationResult.UNKNOWN;
        }
    }

    /** Probes the method's acyclic-input specialisation entries ({@code <entry>__nc…__sj…})
     *  in turn and returns the FIRST that RaTI proves terminating, or {@code null} if none
     *  does — the conditional (acyclic-inputs) tier. The winning entry's
     *  {@link ClpPlContext} suffix names which arguments the proof assumed acyclic/disjoint,
     *  so the report can render the precondition. */
    private static String proveAcyclicRankingWhich(RatiProver rati,
            ItsExporter.Result its, String method, long deadlineNanos) {
        if (its == null) return null;
        String defaultEntry = its.entryByMethod.get(method);
        if (defaultEntry == null) return null;
        String prefix = defaultEntry + "__";
        for (ItsLocation l : its.its.locations()) {
            if (l.name().startsWith(prefix)
                    && proveRatiFrom(rati, its, l.name(), deadlineNanos) == TerminationResult.TERMINATES)
                return l.name();
        }
        return null;
    }

    /**
     * Proves the method's CLOSED-WORLD guaranteed-context sub-system: the start functor
     * whose input context is the meet over the method's in-program call sites
     * ({@link ItsExporter.Result#guaranteedEntryByMethod}). Every actual entry satisfies
     * that meet, so a TERMINATES here is an UNCONDITIONAL whole-program proof (unlike the
     * speculative {@link #proveAcyclicRankingWhich}). UNKNOWN when the method has no such
     * refinement (its guaranteed context is just DEFAULT).
     */
    private static TerminationResult proveGuaranteedRanking(RatiProver rati,
            ItsExporter.Result its, String method) {
        return proveGuaranteedRanking(rati, its, method, 0L);
    }

    private static TerminationResult proveGuaranteedRanking(RatiProver rati,
            ItsExporter.Result its, String method, long deadlineNanos) {
        if (its == null) return TerminationResult.UNKNOWN;
        return proveRatiFrom(rati, its, its.guaranteedEntryByMethod.get(method), deadlineNanos);
    }

    /** Writes the KoAT sub-system reachable from {@code entry} to a temp file and runs RaTI on it. */
    private static TerminationResult proveRatiFrom(RatiProver rati,
            ItsExporter.Result its, String entry) {
        return proveRatiFrom(rati, its, entry, 0L);
    }

    /**
     * As {@link #proveRatiFrom(RatiProver, ItsExporter.Result, String)}, but GATED by a
     * per-method {@code deadlineNanos} ({@link System#nanoTime} scale; {@code 0L} = no budget):
     * a proof reached after the deadline returns UNKNOWN without spawning RaTI, so the running
     * cascade's many proofs collectively cannot keep starting work past the method's budget. It
     * gates the START of a proof; one already begun keeps its own {@code ratiTimeout}. Sound: a
     * budget-curtailed proof is UNKNOWN (an over-approximation), never a wrong verdict.
     */
    private static TerminationResult proveRatiFrom(RatiProver rati,
            ItsExporter.Result its, String entry, long deadlineNanos) {
        if (its == null || entry == null) return TerminationResult.UNKNOWN;
        // The budget GATES the start of a proof, it does not shorten one already begun: a
        // proof reached after the method's deadline returns UNKNOWN without spawning RaTI,
        // bounding the method's aggregate time. Each proof that DOES start keeps RaTI's own
        // per-call timeout, so the budget never shortens a leaf — it only declines to begin
        // new work once the method has spent its allotment.
        if (deadlineNanos > 0L && System.nanoTime() >= deadlineNanos) return TerminationResult.UNKNOWN;
        // Object handoff: hand RaTI the ITS we already hold as a typed object (no KoAT
        // text, no forked JVM by default). Verdict-identical to the fork; falls back to
        // forking the KoAT file on any in-process infrastructure failure (see
        // RatiProver#prove(IntegerTransitionSystem, String, int)).
        TerminationResult r = rati.prove(its.its, entry, 0);
        // Size-change termination as a LAST-RESORT FALLBACK (was a pre-filter; -Dbcterm.sctFirst,
        // default on). The no-Apron disjunctive SCT test is occasionally more precise than RaTI's
        // polyhedral envelope, so it recovers a method the engine leaves UNKNOWN (verdict-identical
        // coverage to running it first — the union of proved methods is the same either way). It is
        // a FALLBACK, not a pre-filter, because under the in-process engine the per-method cost SCT
        // was meant to avoid (forking a RaTI JVM + loading Apron) no longer exists, while SCT's own
        // size-change closure is PSPACE on a dense SCC — so pre-filtering EVERY method paid that
        // closure on the whole easy mass to recover one hard verdict (measured: Kitten −129s wall as
        // a fallback, with 693/83 unchanged). Running it only on the engine's UNKNOWNs keeps the
        // coverage and drops the cost. Sound: SCT only ever returns true for genuine termination.
        if (r != TerminationResult.TERMINATES && SCT_FIRST) {
            if (TIME_SCT) {
                long __t = System.nanoTime();
                boolean sct = SizeChangeTermination.proves(its.its, entry);
                SCT_NS.addAndGet(System.nanoTime() - __t);
                SCT_CALLS.incrementAndGet();
                if (sct) { SCT_WINS.incrementAndGet(); return TerminationResult.TERMINATES; }
            } else if (SizeChangeTermination.proves(its.its, entry)) {
                return TerminationResult.TERMINATES;
            }
        }
        return r;
    }

    /** Prints the method's reachable KoAT ITS, runs iRankFinder; UNKNOWN if unavailable. */
    private static TerminationResult proveIrf(IRankFinderProver irf,
            ItsExporter.Result its, String method, boolean available) {
        if (!available || its == null) return TerminationResult.NOT_AVAILABLE;
        String entry = its.entryByMethod.get(method);
        if (entry == null) return TerminationResult.UNKNOWN;
        try {
            File koat = File.createTempFile("bcterm-" + method + "-", ".koat");
            Files.write(koat.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            TerminationResult r = irf.prove(koat);
            koat.delete();
            return r;
        } catch (IOException e) {
            return TerminationResult.ERROR;
        }
    }

    /**
     * Writes the method's KoAT sub-system to a temp file and asks iRankFinder to
     * <em>prove it non-terminating</em> (a cross-validation disagreement channel).
     */
    private static boolean proveIrfNonTerm(IRankFinderProver irf,
            ItsExporter.Result its, String method, boolean available) {
        if (!available || its == null) return false;
        return proveIrfNonTermFrom(irf, its, its.entryByMethod.get(method), true);
    }

    /** As {@link #proveIrfNonTerm}, on an explicit start functor (e.g. a guaranteed context). */
    private static boolean proveIrfNonTermFrom(IRankFinderProver irf,
            ItsExporter.Result its, String entry, boolean available) {
        if (!available || its == null || entry == null) return false;
        try {
            File koat = File.createTempFile("bcterm-xck-", ".koat");
            Files.write(koat.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            boolean no = irf.provesNonTermination(koat);
            koat.delete();
            return no;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Writes the method's KoAT sub-system to a temp file and asks RaTI to
     * <em>prove it non-terminating</em> (recurrent-set search). Unlike iRF's
     * {@code -nt} engines, RaTI's does fire on these path-length ITSs — this is the
     * disagreement channel of the backend cross-validation.
     */
    private static boolean proveRatiNonTerm(RatiProver rati,
            ItsExporter.Result its, String method) {
        if (its == null) return false;
        return proveRatiNonTermFrom(rati, its, its.entryByMethod.get(method));
    }

    /** As {@link #proveRatiNonTerm}, on an explicit start functor (e.g. a guaranteed context). */
    private static boolean proveRatiNonTermFrom(RatiProver rati,
            ItsExporter.Result its, String entry) {
        if (its == null || entry == null || !RatiProver.isAvailable()) return false;
        try {
            File koat = File.createTempFile("bcterm-xck-rati-", ".koat");
            Files.write(koat.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            boolean no = rati.provesNonTermination(koat);
            koat.delete();
            return no;
        } catch (IOException e) {
            return false;
        }
    }

    /** Where a method's TERMINATES verdict's support rests (backend cross-validation). */
    enum Trust {
        /** A sound prover (RaTI / iRF) proved it — fully confirmed. */
        SOUND_BACKED,
        /** Only the affine backend proves it AND it is within the domain guard. */
        AFFINE_ONLY,
        /** Affine-backend-only but the domain guard flags it — not taken by the portfolio. */
        AFFINE_DECLINED,
        /** No backend proves it (honest UNKNOWN). */
        UNKNOWN
    }

    /**
     * Pure support classification. A sound proof is decisive; otherwise an
     * affine-backend-only proof is taken when the domain guard clears it, and declined
     * when the guard flags it; nothing proving it is UNKNOWN. {@link Trust#AFFINE_ONLY}
     * marks verdicts worth confirming separately.
     */
    static Trust classifyTrust(boolean soundYes, boolean affineYes, boolean guardFlag) {
        if (soundYes) return Trust.SOUND_BACKED;
        if (affineYes && !guardFlag) return Trust.AFFINE_ONLY;
        if (affineYes) return Trust.AFFINE_DECLINED;
        return Trust.UNKNOWN;
    }

    /**
     * Pure disagreement decision: some backend reports the method TERMINATES on its
     * default, UNCONDITIONAL predicate ({@code affineYes} from cTI or {@code soundYes}
     * from RaTI/iRF) <em>and</em> a sound prover disproves the very same ITS
     * ({@code ratiNonTerm} from RaTI's recurrent-set engine or {@code irfNonTerm} from
     * iRF's {@code -nt} engine). Triggering on {@code soundYes} too — not only
     * {@code affineYes} — is what subjects the RaTI-only YESs (the ones most exposed to a
     * RaTI-specific unsoundness, since RaTI proves strictly more than cTI) to the
     * non-termination probe; it also flags RaTI proving non-terminating an ITS it itself
     * ranked. A conditional acyclic-input proof is excluded by construction: both
     * {@code affineYes} and {@code soundYes} use the default (full-ITS) predicate here.
     */
    static boolean isDisagreement(boolean affineYes, boolean soundYes,
            boolean ratiNonTerm, boolean irfNonTerm) {
        return (affineYes || soundYes) && (ratiNonTerm || irfNonTerm);
    }

    /**
     * Backend cross-validation. For each method it compares the sources of a TERMINATES
     * verdict and classifies where its support rests:
     * <ul>
     *   <li>a sound prover (RaTI, then iRF) — a ranking certificate;</li>
     *   <li>the affine CLP(PL) backend (cTI) on the default-context predicate;</li>
     *   <li>{@link NegativeRecursionGuard} — the domain guard the portfolio uses to
     *       confine the affine backend to the non-negative recursion class.</li>
     * </ul>
     * It reports how many TERMINATES verdicts rest on the affine backend alone
     * ({@link Trust#AFFINE_ONLY}, worth confirming separately) and flags
     * <b>disagreements</b>: a sound prover disproving the very ITS the affine backend
     * reports terminating. RaTI's recurrent-set engine drives this channel (iRF's
     * {@code -nt} engine is inert on these path-length ITSs), e.g. on the divergent
     * self-recursion {@code SlotCat2.spin}. Only the affine backend's UNCONDITIONAL
     * (default-predicate) proof participates — a conditional acyclic-input proof has a
     * different premise than a full-ITS non-termination witness, so it is excluded by
     * construction.
     */
    private static void runCrossCheck(Program program, File plFile, ItsExporter.Result its,
            BinTermProver cti, IRankFinderProver irf, RatiProver rati,
            boolean irfAvailable, String methodFilter) {
        boolean ctiAvailable = BinTermProver.findCtiSrc() != null;
        System.out.println("=== Backend cross-validation (affine CLP(PL) vs in-house provers) ===");
        if (!ctiAvailable) {
            System.out.println("[cross-check] affine backend (cTI) unavailable — nothing to cross-validate; aborting.");
            return;
        }
        int affineOnly = 0, disagreements = 0, audited = 0;
        for (Method m : program.getMethods().values()) {
            if (methodFilter != null && !m.getName().equals(methodFilter)) continue;
            if (m.isUnsupported()) continue;
            audited++;
            String name = m.presentationName();

            // The closed-world guaranteed-context functor is an UNCONDITIONAL RaTI proof
            // (Sharing.iter): fold it into soundYes so the sentinel SEES the new YES, and
            // probe ITS ITS for non-termination too — a sound prover refuting the very
            // sub-system RaTI ranked would expose an unsound guaranteed abstraction.
            String gEntry = its.guaranteedEntryByMethod.get(name);
            boolean guaranteedYes = gEntry != null
                    && proveRatiFrom(rati, its, gEntry) == TerminationResult.TERMINATES;
            boolean soundYes = proveRanking(rati, its, name) == TerminationResult.TERMINATES
                    || (irfAvailable && proveIrf(irf, its, name, true) == TerminationResult.TERMINATES)
                    || guaranteedYes;
            boolean affineYes = cti.prove(plFile, methodPredicate(m)) == TerminationResult.TERMINATES;
            boolean guardFlag = NegativeRecursionGuard.mayRecurseNegative(
                    its.its, its.entryByMethod.get(name));
            // Disagreement channel (see isDisagreement): a sound prover disproving the
            // very ITS some backend reports terminating. Triggered on soundYes too, so
            // the RaTI-only YESs receive the non-termination probe. The probes are run
            // lazily only when there is a YES to contradict.
            boolean disagreement = (affineYes || soundYes)
                    && (isDisagreement(affineYes, soundYes,
                            proveRatiNonTerm(rati, its, name),
                            proveIrfNonTerm(irf, its, name, irfAvailable))
                        || (guaranteedYes && isDisagreement(false, true,
                            proveRatiNonTermFrom(rati, its, gEntry),
                            proveIrfNonTermFrom(irf, its, gEntry, irfAvailable))));

            Trust trust = classifyTrust(soundYes, affineYes, guardFlag);
            if (trust == Trust.AFFINE_ONLY) affineOnly++;
            if (disagreement) disagreements++;

            String tag = disagreement ? "  <-- DISAGREEMENT (sound prover disproves the shared ITS)" : "";
            System.out.printf("[cross-check] %-40s sound=%-3s affine=%-3s domain=%-8s -> %s%s%n",
                    m.displayName(),
                    soundYes ? "YES" : "-", affineYes ? "YES" : "-",
                    guardFlag ? "outside" : "ok", trust, tag);
        }
        System.out.println("-------------------------------------------------------------------------");
        System.out.printf("[cross-check] audited %d method(s): affine-only support = %d, "
                + "disagreements = %d%n", audited, affineOnly, disagreements);
        if (disagreements > 0) {
            System.out.println("[cross-check] DISAGREEMENT: a sound prover disproves an ITS the affine "
                    + "backend reports terminating — review (the portfolio takes the affine verdict only "
                    + "within its guarded domain).");
        } else if (affineOnly == 0) {
            System.out.println("[cross-check] OK: every TERMINATES is confirmed by a sound prover or lies "
                    + "within the affine backend's guarded domain.");
        } else {
            System.out.println("[cross-check] NOTE: " + affineOnly + " TERMINATES rest on the affine backend "
                    + "alone (guard-cleared, sound-unconfirmed).");
        }
    }

    /**
     * Formal certification pass (--certify): for every method RaTI proves terminating,
     * export a CPF certificate and have CeTA machine-check it. Read-only assurance — it
     * prints a per-method verdict and a tally, changing nothing. {@code CERTIFIED} is a
     * formally verified proof the path-length ITS terminates; {@code REJECTED} flags an
     * exporter / ranking-soundness bug; {@code NOT_EXPORTABLE} is a proof technique the
     * CPF exporter does not yet encode (loop summary / multiphase / disjunctive).
     */
    private static void runCertify(Program program, ItsExporter.Result its, String methodFilter) {
        System.out.println("=== Formal termination certification (RaTI -> CeTA) ===");
        if (its == null) { System.out.println("[certify] no ITS available; aborting."); return; }
        if (!CetaProver.isAvailable()) {
            System.out.println("[certify] CeTA unavailable — fetch it with solvers/ceta/fetch.sh and build "
                    + "the RaTI submodule (git submodule update --init && mvn -f solvers/rati package). Aborting.");
            return;
        }
        RatiProver rati = new RatiProver();
        CetaProver ceta = new CetaProver();
        int cert = 0, rej = 0, noexp = 0, other = 0, yes = 0, audited = 0;
        for (Method m : program.getMethods().values()) {
            if (methodFilter != null && !m.getName().equals(methodFilter)) continue;
            if (m.isUnsupported()) continue;
            String entry = its.entryByMethod.get(m.presentationName());
            if (entry == null) continue;
            // When the default (worst-case) context is not provable, fall back to the
            // closed-world guaranteed-context functor — an unconditional whole-program
            // proof (Sharing.iter). Certifying it certifies the program's use of the method.
            String guaranteed = its.guaranteedEntryByMethod.get(m.presentationName());
            audited++;
            try {
                File koat = File.createTempFile("bcterm-certify-", ".koat");
                Files.write(koat.toPath(),
                        KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
                // Only methods RaTI proves terminating have something to certify.
                if (rati.prove(koat) != TerminationResult.TERMINATES) {
                    if (guaranteed != null) {
                        Files.write(koat.toPath(),
                                KoatPrinter.print(its.its, guaranteed).getBytes(StandardCharsets.UTF_8));
                    }
                    if (guaranteed == null || rati.prove(koat) != TerminationResult.TERMINATES) {
                        koat.delete();
                        System.out.printf("[certify] %-40s -> (not proved terminating; nothing to certify)%n",
                                m.displayName());
                        continue;
                    }
                }
                yes++;
                CetaProver.CetaResult r = ceta.certify(koat);
                koat.delete();
                switch (r) {
                    case CERTIFIED:      cert++;  break;
                    case REJECTED:       rej++;   break;
                    case NOT_EXPORTABLE: noexp++; break;
                    default:             other++; break;
                }
                System.out.printf("[certify] %-40s -> %s%n", m.displayName(), r);
            } catch (IOException e) {
                other++;
                System.out.printf("[certify] %-40s -> ERROR (%s)%n", m.displayName(), e.getMessage());
            }
        }
        System.out.println("-------------------------------------------------------------------------");
        System.out.printf("[certify] audited %d method(s); %d proved terminating: "
                + "CERTIFIED=%d REJECTED=%d not-exportable=%d other=%d%n",
                audited, yes, cert, rej, noexp, other);
        if (rej > 0)
            System.out.println("[certify] REJECTED: CeTA refused a certificate RaTI produced — an exporter "
                    + "or ranking-soundness bug to review.");
        else if (yes > 0 && cert == yes)
            System.out.println("[certify] OK: every termination verdict is formally machine-checked by CeTA.");
        else if (noexp > 0)
            System.out.println("[certify] NOTE: " + noexp + " terminating method(s) use a proof shape the CPF "
                    + "exporter does not yet encode (sound, just uncertified).");
    }

    /** Entry candidates for the report when no method is specified: {@code main}-style methods. */
    private static boolean isEntryMethod(Method m) {
        return m.isStatic() && m.getName().startsWith("main");
    }

    private static File siblingFile(File classFile, String ext) {
        String name = classFile.getName();
        String base = name.endsWith(".class") ? name.substring(0, name.length() - 6) : name;
        return new File(classFile.getParentFile(), base + ext);
    }

    private static String methodPredicate(Method m) {
        return "m_" + m.functorBase();
    }

    /**
     * Whether some acyclic-input specialisation {@code m_<base>__nc…} of the
     * method proves terminating with cTI. These context predicates carry the
     * STRICT path-length decrease that the default (possibly-cyclic) context
     * lacks, so they prove list/tree traversals for acyclic inputs. Returns
     * {@code true} as soon as one proves.
     */
    /**
     * Def 50/51 first pass: writes the FULL sound CLP (all divergent clauses present)
     * to {@code plFile} and returns the {@code functorBase()}s of the callees that
     * terminate for EVERY input — their default-context predicate {@code m_<base>}
     * proves terminating over that CLP. Those are exactly the callees whose divergent
     * clause (6) may be soundly dropped (a universally terminating callee can never
     * cause the caller to diverge). Only the small set of candidate callees collected
     * at composed-eligible sites is proved, not every method. Best-effort: any I/O
     * failure yields an empty set (no drop). When the returned set is empty, the CLP
     * already in {@code plFile} is the final one (no re-export needed).
     */
    private static java.util.Set<String> certifyUniversalCallees(Program program, File plFile) {
        // Collect the candidate callees (those at composed-eligible sites) DURING the
        // pass-1 export, so we prove only that small set — not every method. The
        // collector and the (empty) drop set are passed per-export via ExportOptions
        // rather than through global mutable state.
        java.util.Set<String> candidates = new java.util.LinkedHashSet<String>();
        java.util.Set<String> certified = new java.util.LinkedHashSet<String>();
        try {
            try (PrintWriter pw = new PrintWriter(plFile)) {
                pw.print(ClpPlExporter.export(program, ExportOptions.collecting(candidates)));
            }
            BinTermProver cti = new BinTermProver();
            for (String base : new java.util.LinkedHashSet<String>(candidates)) {
                if (cti.prove(plFile, "m_" + base) == TerminationResult.TERMINATES) {
                    certified.add(base);
                }
            }
        } catch (IOException e) {
            return java.util.Collections.emptySet();
        }
        return certified;
    }

    /**
     * Re-exports the whole-program ITS with the RaTI-backed clause-(6) drop applied: the
     * sound analogue of {@link #certifyUniversalCallees} (which backs the cTI .pl drop)
     * for callees cTI cannot certify. A pure collecting pass enumerates the in-program
     * callees (divergent-edge targets); each one's DEFAULT (worst-case, all-inputs)
     * sub-system is certified terminating with RaTI <em>on the drop-free ITS</em>; the
     * certified callees' divergent edges are then dropped in a re-export. Because a
     * certified callee can never diverge, its divergent edge is infeasible and removing
     * it keeps the ITS a sound over-approximation — so a caller whose only infinite path
     * was that edge (Diff.main) becomes rankable. Returns the original ITS unchanged when
     * nothing qualifies (no candidates, or none certified), so it is a no-op elsewhere.
     */
    private static ItsExporter.Result refineWithDivergentDrop(Program program,
            ItsExporter.Result its, java.util.Set<String> candidates) {
        if (its == null) return its;
        // candidates are harvested during the caller's INITIAL export (a sink threaded
        // through the export that already runs), so we no longer launch a full second
        // ReturnSummaries fixpoint here purely to collect them — at whole-jar scale that
        // discarded fixpoint was ~1/3 of the export wall-clock. The set is identical, so
        // the resulting ITS is byte-for-byte the same; only the drop re-export below (when
        // some callee actually qualifies) rebuilds, exactly as before.
        if (candidates.isEmpty()) return its;
        RatiProver rati = new RatiProver();
        java.util.Map<String, String> nameByBase = new java.util.HashMap<String, String>();
        for (Method m : program.getMethods().values()) {
            nameByBase.put(m.functorBase(), m.presentationName());
        }
        // Resolve each candidate to a known in-program method ONCE; external/unresolved
        // callees (no name) are never droppable. Preserve candidate iteration order so the
        // droppable set — and thus the re-exported ITS — is identical regardless of how the
        // proofs are scheduled.
        java.util.List<String> toProve = new java.util.ArrayList<String>();
        for (String base : candidates) {
            if (nameByBase.get(base) != null) toProve.add(base);
        }
        java.util.Set<String> droppable = new java.util.LinkedHashSet<String>();
        long __tcp = System.nanoTime();
        // As in the ranking cascade, parallel drop-proofs are safe only while each RaTI call is
        // a separate process. With the in-process handoff they share this JVM's native Apron,
        // which is not concurrent-safe, so serialise them when in-process is live (the default).
        boolean inProc = !"false".equalsIgnoreCase(System.getProperty("bcterm.ratiInProcess", "true"));
        boolean parallel = !"false".equals(System.getProperty("bcterm.rankParallel"))
                && !inProc
                && toProve.size() > 1;
        if (parallel) {
            // Each callee proof is an independent RaTI sub-process reading the (read-only)
            // shared ITS, and RaTI is a pure function of its KoAT bytes (cache is a
            // ConcurrentHashMap, temp files are unique) — so proving the candidates
            // concurrently changes only the wall-clock, not which ones rank. The droppable
            // verdict is order-independent (a set), so the re-exported ITS is byte-identical
            // to the sequential drop. Sized to the cores, like the ranking cascade pool.
            int threads = Integer.getInteger("bcterm.rankThreads",
                    Math.max(3, Runtime.getRuntime().availableProcessors()));
            ExecutorService pool = Executors.newFixedThreadPool(
                    Math.min(threads, toProve.size()), r -> {
                        Thread t = new Thread(r, "rati-drop");
                        t.setDaemon(true);
                        return t;
                    });
            try {
                java.util.Map<String, Future<TerminationResult>> futures =
                        new java.util.LinkedHashMap<String, Future<TerminationResult>>();
                for (final String base : toProve) {
                    final String name = nameByBase.get(base);
                    futures.put(base, pool.submit(() -> proveRanking(rati, its, name)));
                }
                for (Map.Entry<String, Future<TerminationResult>> e : futures.entrySet()) {
                    if (await(e.getValue()) == TerminationResult.TERMINATES) droppable.add(e.getKey());
                }
            } finally {
                pool.shutdownNow();
            }
        } else {
            for (String base : toProve) {
                String name = nameByBase.get(base);
                if (proveRanking(rati, its, name) == TerminationResult.TERMINATES) {
                    droppable.add(base);
                }
            }
        }
        if (Boolean.getBoolean("bcterm.timeMethods")) {
            System.err.printf("[timeDrop] candidateProve=%.0fms candidates=%d droppable=%d reExport=%b parallel=%b%n",
                    (System.nanoTime() - __tcp) / 1e6, candidates.size(), droppable.size(),
                    !droppable.isEmpty(), parallel);
        }
        if (droppable.isEmpty()) return its;
        // Reuse the drop-independent state already built for `its` (cyclicity, contexts,
        // guaranteed, and crucially the ReturnSummaries fixpoint — ~57% of export wall-clock
        // at whole-jar scale). The drop only suppresses divergent edges in the buildLoop, so
        // this is byte-identical to a fresh export(program, droppable, null) but skips the
        // second fixpoint. Fall back to a full export if the state is absent (e.g. an `its`
        // deserialized from the fork, which never reaches this in-process path anyway).
        if (its.state != null) return ItsExporter.buildFrom(its.state, droppable, null, false);
        return ItsExporter.export(program, droppable, null);
    }

    /** Cross-process carrier for the ITS-export subprocess result (see forkItsExport). */
    private static final class ExportPayload implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        final ItsExporter.Result result;
        /** presentationName of each method the child's analysis marked unsupported. */
        final java.util.List<String> unsupported;
        ExportPayload(ItsExporter.Result result, java.util.List<String> unsupported) {
            this.result = result;
            this.unsupported = unsupported;
        }
    }

    /**
     * Whether to build the whole-program ITS in a throwaway subprocess rather than in
     * this JVM. The ITS build is the only Apron-heavy phase; at whole-jar scale its
     * transient native polyhedra accumulate faster than the Cleaner frees them, so a
     * long-lived process bloats by gigabytes. Isolating it lets the OS reclaim that
     * memory wholesale on the child's exit. Gated on program size so the common
     * small-input path (and the test suite) keeps exporting in-process with no fork
     * overhead. Override with {@code -Dbcterm.forkExport=always|never} or the method
     * threshold {@code -Dbcterm.forkExportThreshold} (default 600).
     */
    private static boolean shouldForkExport(Program program) {
        String mode = System.getProperty("bcterm.forkExport", "auto");
        if (mode.equals("never")) return false;
        if (mode.equals("always")) return true;
        int threshold = Integer.getInteger("bcterm.forkExportThreshold", 600).intValue();
        return program.getMethods().size() >= threshold;
    }

    /**
     * Builds the whole-program ITS (with the RaTI divergent drop) in a child JVM that
     * exits afterward, so every native Apron polyhedron is freed by the OS instead of
     * lingering in this process. Re-execs this same Main with {@code --__its-fork=<tmp>}
     * plus the original arguments; the child {@linkplain ItsExporter#export exports} and
     * serialises an {@link ExportPayload}, which we read back here. The result is byte-for
     * -byte the same ITS an in-process export would produce. On any failure we fall back
     * to an in-process export so a fork problem never costs a verdict (only the RAM
     * benefit). A modest child heap (-Dbcterm.forkExportXmx) can be set to make GC — and
     * thus Apron's Cleaner — keep pace with allocation.
     */
    private static ItsExporter.Result forkItsExport(String[] args, Program program, boolean dropAtExport) {
        File tmp = null;
        try {
            tmp = File.createTempFile("bcterm-its", ".ser");
            String javaBin = System.getProperty("java.home") + File.separator + "bin"
                    + File.separator + "java";
            java.util.List<String> cmd = new java.util.ArrayList<String>();
            cmd.add(javaBin);
            String xmx = System.getProperty("bcterm.forkExportXmx", "");
            if (!xmx.isEmpty()) cmd.add("-Xmx" + xmx);
            // Pace the export's transient native Apron allocation so the child's peak RSS
            // stays bounded (see ReturnSummaries' bcterm.gcEveryUnits). Default cadence is
            // applied only in the subprocess, leaving the in-process path untouched.
            String gcEvery = System.getProperty("bcterm.forkExportGcEvery", "40");
            if (!gcEvery.equals("0")) cmd.add("-Dbcterm.gcEveryUnits=" + gcEvery);
            // Diagnostic hook: -Dbcterm.forkJfr=<file> records a Java Flight Recorder
            // profile of the export subprocess (where the path-length fixpoint runs) so
            // its hot methods can be inspected. Inert when unset; profiling only.
            String jfr = System.getProperty("bcterm.forkJfr", "");
            if (!jfr.isEmpty()) {
                cmd.add("-XX:StartFlightRecording=filename=" + jfr
                        + ",settings=profile,dumponexit=true");
            }
            // Forward the caller's bcterm.* tuning (dimensionality cap, memo bypass, …) to
            // the child: the export — and so the §8 cap in PLPolyhedron — runs there, not
            // here, so an override set on the parent JVM would otherwise be silently lost
            // and the child would fall back to defaults. gcEveryUnits is set explicitly
            // above (subprocess-only cadence) and must not be overwritten by a parent value.
            for (String name : System.getProperties().stringPropertyNames()) {
                if (name.startsWith("bcterm.") && !name.equals("bcterm.gcEveryUnits")) {
                    cmd.add("-D" + name + "=" + System.getProperty(name));
                }
            }
            cmd.add("-cp");
            cmd.add(System.getProperty("java.class.path"));
            cmd.add(Main.class.getName());
            cmd.add("--__its-fork=" + tmp.getAbsolutePath());
            for (String a : args) cmd.add(a);
            Process p = new ProcessBuilder(cmd).inheritIO().start();
            int code = p.waitFor();
            if (code != 0) throw new IOException("ITS-export subprocess exited with " + code);
            ExportPayload payload;
            try (java.io.ObjectInputStream ois = new java.io.ObjectInputStream(
                    new java.io.BufferedInputStream(new java.io.FileInputStream(tmp)))) {
                payload = (ExportPayload) ois.readObject();
            }
            if (!payload.unsupported.isEmpty()) {
                java.util.Set<String> unsup = new java.util.HashSet<String>(payload.unsupported);
                for (Method m : program.getMethods().values()) {
                    if (unsup.contains(m.presentationName())) {
                        m.markUnsupported("analysis failed (in ITS-export subprocess)");
                    }
                }
            }
            return payload.result;
        } catch (Exception ex) {
            System.err.println("[BCTerm] ITS-export subprocess failed (" + ex
                    + ") — falling back to in-process export");
            if (dropAtExport && RatiProver.isAvailable()) {
                java.util.Set<String> candidates = new java.util.LinkedHashSet<String>();
                ItsExporter.Result r =
                        ItsExporter.export(program, java.util.Collections.<String>emptySet(), candidates);
                return refineWithDivergentDrop(program, r, candidates);
            }
            return ItsExporter.export(program);
        } finally {
            if (tmp != null) tmp.delete();
        }
    }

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
        } catch (IOException ignored) {}
        return new java.util.ArrayList<String>(preds);
    }

    /**
     * Whole-program coverage summary: how many classes/methods were loaded and how
     * many could actually be modelled vs. reported UNKNOWN because of an unmodelled
     * opcode or an analysis failure (the fail-safe). Makes the open-world / opcode
     * gaps explicit instead of hiding them behind a clean-looking verdict list.
     */
    private static void printCoverage(Program program) {
        java.util.Set<String> classes = new java.util.TreeSet<String>();
        int total = 0, modelled = 0;
        java.util.Map<String, Integer> unsupportedReasons = new java.util.LinkedHashMap<String, Integer>();
        for (Method m : program.getMethods().values()) {
            total++;
            classes.add(m.getDeclaringClass());
            if (m.isUnsupported()) {
                String reason = m.getUnsupportedReason() == null ? "unknown" : m.getUnsupportedReason();
                unsupportedReasons.merge(reason, 1, Integer::sum);
            } else {
                modelled++;
            }
        }
        System.out.println();
        System.out.printf("[BCTerm] Coverage: %d class(es), %d method(s) — %d modelled, %d UNKNOWN%n",
                classes.size(), total, modelled, total - modelled);
        for (java.util.Map.Entry<String, Integer> e : unsupportedReasons.entrySet()) {
            System.out.printf("           %d × %s%n", e.getValue(), e.getKey());
        }
    }
}
