package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

import fr.univreunion.bcterm.clp.ClpPlExporter;
import fr.univreunion.bcterm.clp.ExportOptions;
import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.clp.PolyClpRelationBuilder;
import fr.univreunion.bcterm.its.ItsLocation;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.ComplexityResult;
import fr.univreunion.bcterm.solver.IRankFinderProver;
import fr.univreunion.bcterm.solver.NegativeRecursionGuard;
import fr.univreunion.bcterm.solver.RatiProver;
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
 *          → Integer Transition System ──→ iRankFinder   (lifts cTI's ranking limits)
 *          → TERMINATES / UNKNOWN per method
 * </pre>
 *
 * <p>Usage: {@code bcterm <Example.class> [method] [--cti|--irankfinder|--ranking|--portfolio] [--koat]}
 * <ul>
 *   <li>{@code --portfolio} (default): cTI first, then the in-house linear-ranking
 *       synthesiser, then iRankFinder, as fallbacks for the methods cTI leaves
 *       UNKNOWN.</li>
 *   <li>{@code --cti}: cTI only (the paper-faithful CLP(PL) backend).</li>
 *   <li>{@code --irankfinder}: iRankFinder only (external ranking backend, needs Docker).</li>
 *   <li>{@code --ranking}: in-house Farkas/ADFG lexicographic ranking only (no external tool).</li>
 *   <li>{@code --koat}: also write each method's KoAT-format ITS next to the .class.</li>
 * </ul>
 * The CLP(PL) source is always written to a {@code .pl} next to the {@code .class}.
 */
public final class Main {

    private Main() {}

    private enum Backend { CTI, IRANKFINDER, RANKING, PORTFOLIO }

    public static void main(String[] args) throws IOException {
        String classArg = null, methodFilter = null;
        Backend backend = Backend.PORTFOLIO;
        boolean dumpKoat = false;
        boolean complexity = false;
        boolean crossCheck = false;

        for (String a : args) {
            if (a.equals("--cti")) backend = Backend.CTI;
            else if (a.equals("--irankfinder") || a.equals("--irf")) backend = Backend.IRANKFINDER;
            else if (a.equals("--ranking")) backend = Backend.RANKING;
            else if (a.equals("--portfolio")) backend = Backend.PORTFOLIO;
            else if (a.equals("--koat")) dumpKoat = true;
            else if (a.equals("--complexity")) complexity = true;
            else if (a.equals("--cross-check")) crossCheck = true;
            else if (a.startsWith("--")) { System.err.println("Unknown option: " + a); System.exit(64); }
            else if (classArg == null) classArg = a;
            else if (methodFilter == null) methodFilter = a;
        }
        if (classArg == null) {
            System.err.println("Usage: bcterm <Example.class> [method] "
                    + "[--cti|--irankfinder|--ranking|--portfolio] [--koat] [--complexity]");
            System.exit(64);
        }
        File classFile = new File(classArg);
        if (!classFile.isFile()) {
            System.err.println("Not a regular file: " + classFile);
            System.exit(66);
        }

        Program program = ClassFileImporter.fromFile(classFile);

        // --- CLP(PL) export (always; the cTI artifact + paper-faithful output) ---
        // The faithful Def 53 clause (5)/(6) encoding is unconditional. On top of it,
        // the divergent-clause DROP (sound cTI analogue of BinTerm's per-SCC ranking)
        // is on by default: a first cTI pass over the FULL sound CLP certifies which
        // callees terminate for EVERY input (their clause (6) is then redundant and
        // omitted, letting cTI rank a loop-with-call traversal). Skipped for the ITS
        // backend or when cTI is absent, and disable-able with -Dbcterm.divergentDrop=false.
        File plFile = siblingFile(classFile, ".pl");
        boolean dropOn = PolyClpRelationBuilder.divergentDrop
                && backend != Backend.IRANKFINDER && backend != Backend.RANKING
                && BinTermProver.findCtiSrc() != null;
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

        // --- Whole-program Integer Transition System (for iRankFinder / KoAT dump / complexity) ---
        ItsExporter.Result its = null;
        if (backend != Backend.CTI || dumpKoat || complexity || crossCheck) {
            its = ItsExporter.export(program);
        }
        if (dumpKoat && its != null) {
            File koatDir = siblingFile(classFile, ".koat.d");
            koatDir.mkdirs();
            for (Map.Entry<String, String> e : its.entryByMethod.entrySet()) {
                File f = new File(koatDir, e.getKey() + ".koat");
                Files.write(f.toPath(),
                        KoatPrinter.print(its.its, e.getValue()).getBytes(StandardCharsets.UTF_8));
            }
            System.out.println("[BCTerm] KoAT ITS written to: " + koatDir.getAbsolutePath() + "/");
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

        // --- Soundness cross-check audit (--cross-check) -----------------------
        // Systematic trust-boundary audit (roadmap D.1): for every method, compare
        // the UNSOUND paper backend (cTI) against the SOUND backends (RaTI / iRF) and
        // the negative-recursion guard, and classify where each TERMINATES verdict's
        // trust actually rests. Reports the residual risk surface — TERMINATES that
        // rests on cTI ALONE (unconfirmed by a sound prover, unflagged by the guard)
        // — which is exactly what a CeTA certification pass (D.2) would target. A
        // separate read-only mode; it does not change any verdict.
        if (crossCheck) {
            runCrossCheck(program, plFile, its, cti, irf, rati, irfAvailable, methodFilter);
            return;
        }

        boolean anyResult = false;
        for (Method m : program.getMethods().values()) {
            if (methodFilter != null && !m.getName().equals(methodFilter)) continue;
            anyResult = true;

            // Fail-safe: a method with an unmodelled opcode is not analysed at all
            // (its body would be a corrupted model). Report it honestly as UNKNOWN.
            if (m.isUnsupported()) {
                System.out.printf("[BCTerm] %s%s : %s  (%s)%n",
                        m.getName(), m.getSignature(),
                        TerminationResult.UNKNOWN, m.getUnsupportedReason());
                continue;
            }

            TerminationResult result;
            String via;
            // When only an acyclic-input specialisation of the method proves
            // terminating (the default, possibly-cyclic context does not), the
            // verdict is CONDITIONAL — the method terminates for acyclic inputs,
            // the program's data structures being acyclic at the real call sites
            // (the article's whole-program result). Surfaced as "(acyclic inputs)".
            boolean conditional = false;
            switch (backend) {
                case CTI:
                    result = cti.prove(plFile, methodPredicate(m)); via = "cTI";
                    if (result != TerminationResult.TERMINATES
                            && proveAcyclicContext(cti, plFile, m)) {
                        result = TerminationResult.TERMINATES; conditional = true;
                    }
                    break;
                case IRANKFINDER:
                    result = proveIrf(irf, its, m.presentationName(), irfAvailable); via = "iRankFinder"; break;
                case RANKING:
                    result = proveRanking(rati, its, m.presentationName()); via = "RaTI";
                    if (result != TerminationResult.TERMINATES) {
                        TerminationResult r = proveAcyclicRanking(rati, its, m.presentationName());
                        if (r == TerminationResult.TERMINATES) { result = r; conditional = true; }
                    }
                    break;
                default: { // PORTFOLIO — SOUND backends first (RaTI, then iRF), cTI last.
                    // RaTI (in-house Farkas/ADFG ranking) and iRankFinder are sound:
                    // only a real ranking certificate yields TERMINATES. cTI is the
                    // paper-faithful CLP(PL) backend but is unsound on relations whose
                    // progress variable can be negative (it assumes a non-negative
                    // level mapping — CLP(N)); the path-length model lets integer
                    // locals go negative (Def 24), which escapes that envelope. So a
                    // sound backend decides the verdict whenever it can; cTI only fills
                    // the gaps it leaves, attributed "via cTI" so an unconfirmed proof
                    // (e.g. a negative-pinned loop) is visible as cTI-sourced.
                    result = proveRanking(rati, its, m.presentationName()); via = "RaTI";
                    if (result != TerminationResult.TERMINATES && irfAvailable) {
                        TerminationResult r = proveIrf(irf, its, m.presentationName(), true);
                        if (r == TerminationResult.TERMINATES) { result = r; via = "iRankFinder"; }
                    }
                    // cTI fallback — trusted only when the method's recursion stays in
                    // cTI's sound (non-negative) domain. A negative-capable recursion
                    // escapes cTI's non-negative level mapping, where it returns a
                    // spurious "terminates"; there the sound backends' verdict stands.
                    boolean ctiNegRisk = NegativeRecursionGuard.mayRecurseNegative(
                            its.its, its.entryByMethod.get(m.presentationName()));
                    if (result != TerminationResult.TERMINATES && !ctiNegRisk) {
                        TerminationResult r = cti.prove(plFile, methodPredicate(m));
                        if (r == TerminationResult.TERMINATES) { result = r; via = "cTI"; }
                    }
                    // Conditional (acyclic-input) tier — sound ranker first, then cTI.
                    if (result != TerminationResult.TERMINATES) {
                        TerminationResult r = proveAcyclicRanking(rati, its, m.presentationName());
                        if (r == TerminationResult.TERMINATES) { result = r; via = "RaTI"; conditional = true; }
                    }
                    if (result != TerminationResult.TERMINATES && !ctiNegRisk
                            && proveAcyclicContext(cti, plFile, m)) {
                        result = TerminationResult.TERMINATES; via = "cTI"; conditional = true;
                    }
                }
            }
            System.out.printf("[BCTerm] %s%s : %s  (%svia %s)%n",
                    m.getName(), m.getSignature(), result,
                    conditional ? "acyclic inputs, " : "", via);
        }

        if (!anyResult) {
            System.err.println("No methods matched"
                    + (methodFilter != null ? " '" + methodFilter + "'" : ""));
            System.exit(1);
        }

        printCoverage(program);

        // --- Complexity bounds (KoAT) on the same ITS ---
        if (complexity) {
            System.out.println();
            if (!KoatProver.isAvailable()) {
                System.err.println("[BCTerm] koat2 not found — fetch it with: solvers/koat/fetch.sh");
            } else {
                KoatProver koat = new KoatProver();
                for (Method m : program.getMethods().values()) {
                    if (methodFilter != null && !m.getName().equals(methodFilter)) continue;
                    if (m.isUnsupported()) {
                        System.out.printf("[KoAT] %s%s : %s  (%s)%n", m.getName(),
                                m.getSignature(), ComplexityResult.UNAVAILABLE, m.getUnsupportedReason());
                        continue;
                    }
                    ComplexityResult c = complexityOf(koat, its, m.presentationName());
                    System.out.printf("[KoAT] %s%s : %s%n", m.getName(), m.getSignature(), c);
                }
            }
        }

        // --- Article-style report (cTI-based), per main-style entry method ---
        if (backend != Backend.IRANKFINDER && !complexity) {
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

    /** Prints the method's reachable KoAT ITS, runs KoAT2 for a complexity bound. */
    private static ComplexityResult complexityOf(KoatProver koat,
            ItsExporter.Result its, String method) {
        if (its == null) return ComplexityResult.UNAVAILABLE;
        String entry = its.entryByMethod.get(method);
        if (entry == null) return ComplexityResult.UNAVAILABLE;
        try {
            File f = File.createTempFile("bcterm-" + method + "-", ".koat");
            Files.write(f.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            ComplexityResult c = koat.analyse(f);
            f.delete();
            return c;
        } catch (IOException e) {
            return ComplexityResult.UNAVAILABLE;
        }
    }

    /** Runs RaTI on the KoAT sub-system reachable from the method's ITS entry. */
    private static TerminationResult proveRanking(RatiProver rati,
            ItsExporter.Result its, String method) {
        if (its == null) return TerminationResult.UNKNOWN;
        return proveRatiFrom(rati, its, its.entryByMethod.get(method));
    }

    /**
     * Probes the method's acyclic-input context specialisations ({@code <entry>__nc…}):
     * each is a separate KoAT sub-system (its own start functor) carrying the strict
     * path-length decrease the default (possibly-cyclic) context lacks, so a recursive
     * list traversal ranks there. Emits one KoAT file per context and runs RaTI on it,
     * returning TERMINATES as soon as one proves — the conditional (acyclic-inputs)
     * whole-program result.
     */
    private static TerminationResult proveAcyclicRanking(RatiProver rati,
            ItsExporter.Result its, String method) {
        if (its == null) return TerminationResult.UNKNOWN;
        String defaultEntry = its.entryByMethod.get(method);
        if (defaultEntry == null) return TerminationResult.UNKNOWN;
        String prefix = defaultEntry + "__";
        for (ItsLocation l : its.its.locations()) {
            if (l.name().startsWith(prefix)
                    && proveRatiFrom(rati, its, l.name()) == TerminationResult.TERMINATES)
                return TerminationResult.TERMINATES;
        }
        return TerminationResult.UNKNOWN;
    }

    /** Writes the KoAT sub-system reachable from {@code entry} to a temp file and runs RaTI on it. */
    private static TerminationResult proveRatiFrom(RatiProver rati,
            ItsExporter.Result its, String entry) {
        if (its == null || entry == null) return TerminationResult.UNKNOWN;
        try {
            File koat = File.createTempFile("bcterm-rati-", ".koat");
            Files.write(koat.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            TerminationResult r = rati.prove(koat);
            koat.delete();
            return r;
        } catch (IOException e) {
            return TerminationResult.ERROR;
        }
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
     * <em>prove it non-terminating</em> (the cross-check contradiction channel).
     */
    private static boolean proveIrfNonTerm(IRankFinderProver irf,
            ItsExporter.Result its, String method, boolean available) {
        if (!available || its == null) return false;
        String entry = its.entryByMethod.get(method);
        if (entry == null) return false;
        try {
            File koat = File.createTempFile("bcterm-xck-" + method + "-", ".koat");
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
     * contradiction channel that gives the cross-check teeth.
     */
    private static boolean proveRatiNonTerm(RatiProver rati,
            ItsExporter.Result its, String method) {
        if (its == null || !RatiProver.isAvailable()) return false;
        String entry = its.entryByMethod.get(method);
        if (entry == null) return false;
        try {
            File koat = File.createTempFile("bcterm-xck-rati-" + method + "-", ".koat");
            Files.write(koat.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            boolean no = rati.provesNonTermination(koat);
            koat.delete();
            return no;
        } catch (IOException e) {
            return false;
        }
    }

    /** Where a method's TERMINATES verdict's trust rests (roadmap D.1 audit). */
    enum Trust {
        /** A sound prover (RaTI / iRF) proved it — fully trustworthy. */
        SOUND_BACKED,
        /** Only cTI proves it AND the guard clears it — the residual risk surface. */
        CTI_ONLY_TRUSTED,
        /** Only cTI proves it but the guard flags it — declined by the portfolio (safe). */
        CTI_DECLINED,
        /** No backend proves it (honest UNKNOWN). */
        UNKNOWN
    }

    /**
     * Pure trust classification (roadmap D.1). A sound proof is decisive; otherwise a
     * cTI-only proof is trusted only if the negative-recursion guard clears it, and
     * declined (safe) if the guard flags it; nothing proving it is UNKNOWN. The
     * {@link Trust#CTI_ONLY_TRUSTED} case is the residual risk surface.
     */
    static Trust classifyTrust(boolean soundYes, boolean ctiYes, boolean guardFlag) {
        if (soundYes) return Trust.SOUND_BACKED;
        if (ctiYes && !guardFlag) return Trust.CTI_ONLY_TRUSTED;
        if (ctiYes) return Trust.CTI_DECLINED;
        return Trust.UNKNOWN;
    }

    /**
     * Systematic soundness cross-check (roadmap D.1). For each method it confronts the
     * three sources of a TERMINATES verdict and classifies where trust rests:
     * <ul>
     *   <li>a SOUND prover (RaTI, then iRF) — a real ranking certificate;</li>
     *   <li>the UNSOUND paper backend cTI on the same default-context predicate;</li>
     *   <li>{@link NegativeRecursionGuard} — the heuristic gate the portfolio uses to
     *       decline a cTI-only proof whose recursion can be negative (cTI's blind spot).</li>
     * </ul>
     * The audit's product is the <b>risk surface</b>: methods whose TERMINATES rests on
     * cTI alone, unconfirmed by a sound prover and uncaught by the guard
     * ({@link Trust#CTI_ONLY_TRUSTED}) — the audit doubles as a regression sentinel for
     * that surface. The {@link Trust#CTI_DECLINED} bucket shows the guard doing its job
     * (e.g. the divergent CE 4.1 {@code main_div_neg_diverges}: cTI says TERMINATES,
     * guard flags it, portfolio declines). A CONTRADICTION alarm fires when a sound
     * prover proves the very ITS cTI calls terminating to be non-terminating: RaTI's
     * recurrent-set engine gives this channel teeth (iRF's {@code -nt} engine is inert
     * on these path-length ITSs), e.g. it refutes cTI on the divergent self-recursion
     * {@code SlotCat2.spin}. Only cTI's UNCONDITIONAL (default-predicate) proof can be
     * contradicted — a conditional acyclic-input proof has a different premise than a
     * full-ITS non-termination witness, so it is excluded by construction.
     */
    private static void runCrossCheck(Program program, File plFile, ItsExporter.Result its,
            BinTermProver cti, IRankFinderProver irf, RatiProver rati,
            boolean irfAvailable, String methodFilter) {
        boolean ctiAvailable = BinTermProver.findCtiSrc() != null;
        System.out.println("=== Soundness cross-check (cTI vs sound backends + neg-recursion guard) ===");
        if (!ctiAvailable) {
            System.out.println("[cross-check] cTI unavailable — cannot audit the unsound backend; aborting.");
            return;
        }
        int risk = 0, contradictions = 0, audited = 0;
        for (Method m : program.getMethods().values()) {
            if (methodFilter != null && !m.getName().equals(methodFilter)) continue;
            if (m.isUnsupported()) continue;
            audited++;
            String name = m.presentationName();

            boolean soundYes = proveRanking(rati, its, name) == TerminationResult.TERMINATES
                    || (irfAvailable && proveIrf(irf, its, name, true) == TerminationResult.TERMINATES);
            boolean ctiYes = cti.prove(plFile, methodPredicate(m)) == TerminationResult.TERMINATES;
            boolean guardFlag = NegativeRecursionGuard.mayRecurseNegative(
                    its.its, its.entryByMethod.get(name));
            // Contradiction channel: only meaningful when cTI claims TERMINATES
            // (the default, UNCONDITIONAL predicate — a conditional/acyclic-input
            // cTI proof is NOT contradicted by a full-ITS non-termination witness,
            // and ctiYes here uses that default predicate, so it is excluded by
            // construction). A sound prover proving the SAME ITS non-terminating
            // refutes cTI. RaTI's recurrent-set engine fires on these ITSs where
            // iRF's is inert; both are consulted (either witness suffices).
            boolean contradiction = ctiYes
                    && (proveRatiNonTerm(rati, its, name)
                        || proveIrfNonTerm(irf, its, name, irfAvailable));

            Trust trust = classifyTrust(soundYes, ctiYes, guardFlag);
            if (trust == Trust.CTI_ONLY_TRUSTED) risk++;
            if (contradiction) contradictions++;

            String tag = contradiction ? "  !!! CONTRADICTION (sound prover refutes cTI's ITS)" : "";
            System.out.printf("[cross-check] %-40s sound=%-3s cti=%-3s guard=%-9s -> %s%s%n",
                    m.getName() + m.getSignature(),
                    soundYes ? "YES" : "-", ctiYes ? "YES" : "-",
                    guardFlag ? "neg-risk" : "clear", trust, tag);
        }
        System.out.println("-------------------------------------------------------------------------");
        System.out.printf("[cross-check] audited %d method(s): risk surface (cTI-only trusted) = %d, "
                + "contradictions = %d%n", audited, risk, contradictions);
        if (contradictions > 0) {
            System.out.println("[cross-check] UNSOUNDNESS ALARM: a sound prover refuted cTI on the shared "
                    + "ITS — the verdict path trusts cTI there only if the guard misses it. Investigate.");
        } else if (risk == 0) {
            System.out.println("[cross-check] OK: no TERMINATES rests on cTI alone — every proof is "
                    + "sound-backed or guard-declined.");
        } else {
            System.out.println("[cross-check] NOTE: " + risk + " TERMINATES rest on cTI alone (guard-cleared, "
                    + "sound-unconfirmed) — the surface a CeTA pass (D.2) should certify.");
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
