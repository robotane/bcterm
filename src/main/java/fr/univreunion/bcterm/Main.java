package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.clp.ClpPlExporter;
import fr.univreunion.bcterm.clp.ExportOptions;
import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.clp.PolyClpRelationBuilder;
import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.ItsReachability;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.ComplexityResult;
import fr.univreunion.bcterm.solver.IRankFinderProver;
import fr.univreunion.bcterm.solver.KoatProver;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationReporter;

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
 *
 * <p>The heavy lifting lives in dedicated collaborators (SMELL-01):
 * {@link ItsExportPipeline} (whole-program ITS build, fork child,
 * divergent drop), {@link VerdictLoop} (per-method proofs and verdict lines,
 * driving {@link RankingCascade}), {@link ReportAssembler}/{@link KoatBounds}
 * (grouped report), {@link CrossCheck} and {@link Certification} (assurance
 * passes). This class only parses the command line and sequences the phases.
 */
public final class Main {

    private Main() {}

    enum Backend { CTI, IRANKFINDER, RANKING, PORTFOLIO }

    public static void main(String[] args) throws IOException {
        // Fail fast on a misspelled -Dbcterm.*/rati.*/binterm.*/sct.* flag: the readers
        // are scattered getProperty calls that silently ignore unknown keys, which is
        // fatal for safety kill-switches. CLI entry only — tests set properties directly.
        Flags.rejectUnknown();
        Options opt = Options.parse(args);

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
        final boolean bottomUp = (opt.backend == Backend.RANKING || opt.backend == Backend.PORTFOLIO)
                && Boolean.parseBoolean(System.getProperty("bcterm.bottomUpSummary", "true"));
        final boolean dropAtExport = PolyClpRelationBuilder.divergentDrop
                && !(bottomUp && !opt.dumpKoat && !opt.certify && !opt.crossCheck
                        && !opt.complexity && !opt.acyclicStats);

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
        Program program = ClassFileImporter.fromFile(opt.classFile);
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
        if (opt.forkOut != null) {
            ItsExportPipeline.runForkChild(program, opt.forkOut, dropAtExport, timePhases, __msLoad);
            return;   // child done — JVM exit reclaims every native polyhedron
        }

        File plFile = writeClpIfNeeded(opt, program);

        // --- Whole-program Integer Transition System (for iRankFinder / KoAT dump / complexity) ---
        ItsExporter.Result its = null;
        long __tIts0 = System.nanoTime();
        if (opt.backend != Backend.CTI || opt.dumpKoat || opt.complexity || opt.crossCheck
                || opt.certify || opt.acyclicStats) {
            // Fork-vs-in-process dispatch and the RaTI-backed clause-(6) divergent drop
            // both live in ItsExportPipeline; the produced ITS is byte-identical either way.
            its = ItsExportPipeline.build(args, program, dropAtExport);
        }
        double __msIts = (System.nanoTime() - __tIts0) / 1e6;
        if (timePhases) System.err.printf("[timePhase] %.0f itsExport%n", __msIts);
        if (opt.dumpKoat && its != null) dumpKoatIts(its, opt.classFile);

        // --- T0 measurement (--acyclic-stats) ----------------------------------
        // How many methods terminate trivially: their entry location cannot reach any
        // control cycle in the COMPLETE inter-procedural ITS (no back-edge, no call or
        // divergent edge into a loop, no unsupported step). Each such method is a RaTI
        // spawn we can skip — the count is the real ROI of the acyclic-skip optimisation.
        if (opt.acyclicStats && its != null) {
            reportAcyclicStats(its.its, its.entryByMethod, opt.methodFilter);
            return;
        }

        BinTermProver cti = new BinTermProver();
        IRankFinderProver irf = new IRankFinderProver();
        RatiProver rati = new RatiProver();
        boolean usesIrf = opt.backend == Backend.IRANKFINDER || opt.backend == Backend.PORTFOLIO;
        boolean irfAvailable = usesIrf && IRankFinderProver.isAvailable();
        if (usesIrf && !irfAvailable) {
            System.err.println("[BCTerm] iRankFinder image '" + IRankFinderProver.IMAGE
                    + "' not found — build it with:");
            System.err.println("           docker build -t " + IRankFinderProver.IMAGE
                    + " -f solvers/irankfinder.Dockerfile solvers/irankfinder");
        }
        boolean usesRati = opt.backend == Backend.RANKING || opt.backend == Backend.PORTFOLIO;
        if (usesRati && !RatiProver.isAvailable()) {
            System.err.println("[BCTerm] RaTI jar not found — initialise and build the submodule with:");
            System.err.println("           git submodule update --init && (cd rati && mvn -q package)");
        }

        // --- Backend cross-validation (--cross-check) --------------------------
        // A separate read-only mode; it does not change any verdict.
        if (opt.crossCheck) {
            CrossCheck.run(program, plFile, its, cti, irf, rati, irfAvailable, opt.methodFilter);
            return;
        }

        // --- Formal certification (--certify) ----------------------------------
        // A read-only assurance pass; it does not change any verdict.
        if (opt.certify) {
            Certification.run(program, its, opt.methodFilter);
            return;
        }

        // --- Per-method verdicts (the default path) -----------------------------
        VerdictLoop loop = new VerdictLoop(program, its, plFile, opt.backend, opt.complexity,
                bottomUp, cti, irf, rati, irfAvailable);
        long __tLoop0 = System.nanoTime();
        loop.run(opt.methodFilter);
        loop.printReport();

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
        if (!loop.anyResult) {
            System.err.println("No methods matched"
                    + (opt.methodFilter != null ? " '" + opt.methodFilter + "'" : ""));
            System.exit(1);
        }

        printCoverage(program);

        // --- Complexity bounds (KoAT) on the same ITS ---
        // Suppressed when the grouped report is active: -Dbcterm.report already folds the
        // per-method bounds into its notes (see VerdictLoop's reportKoat), so the flat
        // [KoAT] block here would only duplicate them.
        if (opt.complexity && !loop.report) {
            System.out.println();
            if (!KoatProver.isAvailable()) {
                System.err.println("[BCTerm] koat2 not found — fetch it with: solvers/koat/fetch.sh");
            } else {
                KoatProver koat = new KoatProver();
                for (Method m : program.getMethods().values()) {
                    if (opt.methodFilter != null && !m.getName().equals(opt.methodFilter)) continue;
                    if (m.isUnsupported()) {
                        System.out.printf("[KoAT] %s : %s  (%s)%n", m.displayName(),
                                ComplexityResult.UNAVAILABLE, m.getUnsupportedReason());
                        continue;
                    }
                    ComplexityResult c = KoatBounds.complexityOf(koat, its, m.presentationName());
                    System.out.printf("[KoAT] %s : %s%n", m.displayName(), c);
                }
            }
        }

        // --- Article-style report (cTI-based), per main-style entry method ---
        // Only for the backends that actually produce the CLP(PL) program it reads
        // (writeClpIfNeeded skips the .pl on the ITS paths, so on --ranking this
        // could only print "cTI unavailable" — or worse, read a stale .pl from an
        // earlier --cti run). Also suppressed when the grouped RaTI report
        // (-Dbcterm.report) is active: the cTI engine is intra-procedural here and
        // does not follow a call into a divergent constructor / class initialiser
        // (e.g. Init.n's `A.f = 13` triggers A.<clinit>'s infinite loop), so it
        // would print an unsound "All calls … terminate" directly contradicting
        // the sound grouped report. The grouped report supersedes it.
        if ((opt.backend == Backend.CTI || opt.backend == Backend.PORTFOLIO)
                && !opt.complexity && !loop.report) {
            for (Method m : program.getMethods().values()) {
                if (opt.methodFilter != null && !m.getName().equals(opt.methodFilter)) continue;
                if (opt.methodFilter == null && !isEntryMethod(m)) continue;
                if (m.isUnsupported()) continue;   // no report for an unmodelled body
                System.out.println();
                System.out.println("=== Termination report from entry " + m.getName() + " ===");
                System.out.print(TerminationReporter.report(program, plFile, cti, m.functorBase()));
            }
        }
    }

    /** Parsed command line: input class, optional method filter, backend and mode flags. */
    private static final class Options {
        File classFile;
        String methodFilter;
        // Internal: when set, this JVM is the ITS-export subprocess — it computes the
        // whole-program ITS (the only Apron-heavy phase) and serialises it to this file,
        // then exits so the OS reclaims every native polyhedron. See ItsExportPipeline.
        String forkOut;
        // Default: RaTI (in-house ranking) ALONE. It dominates the affine CLP(PL)
        // backend across the TPDB/Julia09 corpus, so it is the sole default; cTI and
        // the portfolio remain available opt-in (--cti / --portfolio).
        Backend backend = Backend.RANKING;
        boolean dumpKoat;
        boolean complexity;
        boolean crossCheck;
        boolean certify;
        boolean acyclicStats;

        static Options parse(String[] args) {
            Options opt = new Options();
            String classArg = null;
            for (String a : args) {
                if (a.equals("--cti")) opt.backend = Backend.CTI;
                else if (a.equals("--irankfinder") || a.equals("--irf")) opt.backend = Backend.IRANKFINDER;
                else if (a.equals("--ranking")) opt.backend = Backend.RANKING;
                else if (a.equals("--portfolio")) opt.backend = Backend.PORTFOLIO;
                else if (a.equals("--koat")) opt.dumpKoat = true;
                else if (a.equals("--complexity")) opt.complexity = true;
                else if (a.equals("--cross-check")) opt.crossCheck = true;
                else if (a.equals("--certify")) opt.certify = true;
                else if (a.equals("--acyclic-stats")) opt.acyclicStats = true;
                else if (a.startsWith("--__its-fork=")) opt.forkOut = a.substring("--__its-fork=".length());
                else if (a.startsWith("--")) { System.err.println("Unknown option: " + a); System.exit(64); }
                else if (classArg == null) classArg = a;
                else if (opt.methodFilter == null) opt.methodFilter = a;
            }
            if (classArg == null) {
                System.err.println("Usage: bcterm <Example.class> [method] "
                        + "[--ranking|--portfolio|--cti|--irankfinder] [--koat] [--complexity] "
                        + "[--cross-check] [--certify]");
                System.exit(64);
            }
            opt.classFile = new File(classArg);
            if (!opt.classFile.isFile()) {
                System.err.println("Not a regular file: " + opt.classFile);
                System.exit(66);
            }
            return opt;
        }
    }

    /**
     * CLP(PL) export — only when a consumer needs it. The faithful Def 53 clause (5)/(6)
     * program is read SOLELY by the affine CLP(PL) backend (cTI): the CTI and PORTFOLIO
     * backends prove from it, and --cross-check audits against it. RaTI and iRankFinder
     * prove from the ITS alone, so on those paths the .pl is pure overhead (a wasted
     * abstraction pass and an unread file) and is skipped — generate only what the
     * requested backend needs.
     *
     * <p>When it IS written, the divergent-clause DROP (sound cTI analogue of BinTerm's
     * per-SCC ranking) is on by default: a first cTI pass over the FULL sound CLP
     * certifies which callees terminate for EVERY input (their clause (6) is then
     * redundant and omitted, letting cTI rank a loop-with-call traversal). Skipped for
     * the ITS backends or when cTI is absent, and disable-able with
     * {@code -Dbcterm.divergentDrop=false}.
     */
    private static File writeClpIfNeeded(Options opt, Program program) throws IOException {
        File plFile = siblingFile(opt.classFile, ".pl");
        boolean needsPl = opt.backend == Backend.CTI || opt.backend == Backend.PORTFOLIO
                || opt.crossCheck;
        boolean dropOn = needsPl && PolyClpRelationBuilder.divergentDrop
                && opt.backend != Backend.IRANKFINDER && opt.backend != Backend.RANKING
                && BinTermProver.findCtiSrc() != null;
        if (needsPl) {
            if (dropOn) {
                // Pass 1 writes the full sound CLP to plFile and returns the certified
                // callees. Only if some callee qualifies do we re-export with drops —
                // otherwise plFile already holds the correct (drop-free) program.
                java.util.Set<String> certified = ItsExportPipeline.certifyUniversalCallees(program, plFile);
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
        return plFile;
    }

    /** Writes each method's KoAT-format ITS ({@code --koat}) into a {@code .koat.d}
     *  directory next to the input class. */
    private static void dumpKoatIts(ItsExporter.Result its, File classFile) throws IOException {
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

    /** Entry candidates for the report when no method is specified: {@code main}-style methods. */
    private static boolean isEntryMethod(Method m) {
        return m.isStatic() && m.getName().startsWith("main");
    }

    private static File siblingFile(File classFile, String ext) {
        String name = classFile.getName();
        String base = name.endsWith(".class") ? name.substring(0, name.length() - 6) : name;
        return new File(classFile.getParentFile(), base + ext);
    }

    static String methodPredicate(Method m) {
        return "m_" + m.functorBase();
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
