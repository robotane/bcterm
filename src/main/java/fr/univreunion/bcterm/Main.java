package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

import fr.univreunion.bcterm.clp.ClpPlExporter;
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

        for (String a : args) {
            if (a.equals("--cti")) backend = Backend.CTI;
            else if (a.equals("--irankfinder") || a.equals("--irf")) backend = Backend.IRANKFINDER;
            else if (a.equals("--ranking")) backend = Backend.RANKING;
            else if (a.equals("--portfolio")) backend = Backend.PORTFOLIO;
            else if (a.equals("--koat")) dumpKoat = true;
            else if (a.equals("--complexity")) complexity = true;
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
                PolyClpRelationBuilder.droppableCallees = certified;
                try (PrintWriter pw = new PrintWriter(plFile)) { pw.print(ClpPlExporter.export(program)); }
                PolyClpRelationBuilder.droppableCallees = java.util.Collections.emptySet();
            }
        } else {
            try (PrintWriter pw = new PrintWriter(plFile)) { pw.print(ClpPlExporter.export(program)); }
        }
        System.out.println("[BCTerm] CLP(PL) written to: " + plFile.getAbsolutePath());

        // --- Whole-program Integer Transition System (for iRankFinder / KoAT dump / complexity) ---
        ItsExporter.Result its = null;
        if (backend != Backend.CTI || dumpKoat || complexity) {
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
        java.util.Set<String> saved = PolyClpRelationBuilder.droppableCallees;
        PolyClpRelationBuilder.droppableCallees = java.util.Collections.emptySet();
        // Collect the candidate callees (those at composed-eligible sites) DURING the
        // pass-1 export, so we prove only that small set — not every method.
        PolyClpRelationBuilder.dropCandidates = new java.util.LinkedHashSet<String>();
        java.util.Set<String> certified = new java.util.LinkedHashSet<String>();
        try {
            try (PrintWriter pw = new PrintWriter(plFile)) { pw.print(ClpPlExporter.export(program)); }
            java.util.Set<String> candidates =
                    new java.util.LinkedHashSet<String>(PolyClpRelationBuilder.dropCandidates);
            BinTermProver cti = new BinTermProver();
            for (String base : candidates) {
                if (cti.prove(plFile, "m_" + base) == TerminationResult.TERMINATES) {
                    certified.add(base);
                }
            }
        } catch (IOException e) {
            return java.util.Collections.emptySet();
        } finally {
            PolyClpRelationBuilder.droppableCallees = saved;
            PolyClpRelationBuilder.dropCandidates = null;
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
