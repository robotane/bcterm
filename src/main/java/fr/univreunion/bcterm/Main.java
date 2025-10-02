package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

import fr.univreunion.bcterm.clp.ClpPlExporter;
import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.IRankFinderProver;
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
 * <p>Usage: {@code bcterm <Example.class> [method] [--cti|--irankfinder|--portfolio] [--koat]}
 * <ul>
 *   <li>{@code --portfolio} (default): cTI first, iRankFinder as a fallback for the
 *       methods cTI leaves UNKNOWN.</li>
 *   <li>{@code --cti}: cTI only (the paper-faithful CLP(PL) backend).</li>
 *   <li>{@code --irankfinder}: iRankFinder only (ranking-function backend).</li>
 *   <li>{@code --koat}: also write each method's KoAT-format ITS next to the .class.</li>
 * </ul>
 * The CLP(PL) source is always written to a {@code .pl} next to the {@code .class}.
 */
public final class Main {

    private Main() {}

    private enum Backend { CTI, IRANKFINDER, PORTFOLIO }

    public static void main(String[] args) throws IOException {
        String classArg = null, methodFilter = null;
        Backend backend = Backend.PORTFOLIO;
        boolean dumpKoat = false;

        for (String a : args) {
            if (a.equals("--cti")) backend = Backend.CTI;
            else if (a.equals("--irankfinder") || a.equals("--irf")) backend = Backend.IRANKFINDER;
            else if (a.equals("--portfolio")) backend = Backend.PORTFOLIO;
            else if (a.equals("--koat")) dumpKoat = true;
            else if (a.startsWith("--")) { System.err.println("Unknown option: " + a); System.exit(64); }
            else if (classArg == null) classArg = a;
            else if (methodFilter == null) methodFilter = a;
        }
        if (classArg == null) {
            System.err.println("Usage: bcterm <Example.class> [method] "
                    + "[--cti|--irankfinder|--portfolio] [--koat]");
            System.exit(64);
        }
        File classFile = new File(classArg);
        if (!classFile.isFile()) {
            System.err.println("Not a regular file: " + classFile);
            System.exit(66);
        }

        Program program = ClassFileImporter.fromFile(classFile);

        // --- CLP(PL) export (always; the cTI artifact + paper-faithful output) ---
        File plFile = siblingFile(classFile, ".pl");
        try (PrintWriter pw = new PrintWriter(plFile)) { pw.print(ClpPlExporter.export(program)); }
        System.out.println("[BCTerm] CLP(PL) written to: " + plFile.getAbsolutePath());

        // --- Integer Transition Systems (for iRankFinder / KoAT dump) ---
        Map<String, IntegerTransitionSystem> itsByMethod = null;
        if (backend != Backend.CTI || dumpKoat) {
            itsByMethod = ItsExporter.export(program);
        }
        if (dumpKoat && itsByMethod != null) {
            File koatDir = siblingFile(classFile, ".koat.d");
            koatDir.mkdirs();
            for (Map.Entry<String, IntegerTransitionSystem> e : itsByMethod.entrySet()) {
                File f = new File(koatDir, e.getKey() + ".koat");
                Files.write(f.toPath(), KoatPrinter.print(e.getValue()).getBytes(StandardCharsets.UTF_8));
            }
            System.out.println("[BCTerm] KoAT ITS written to: " + koatDir.getAbsolutePath() + "/");
        }

        BinTermProver cti = new BinTermProver();
        IRankFinderProver irf = new IRankFinderProver();
        boolean irfAvailable = backend != Backend.CTI && IRankFinderProver.isAvailable();
        if (backend != Backend.CTI && !irfAvailable) {
            System.err.println("[BCTerm] iRankFinder image '" + IRankFinderProver.IMAGE
                    + "' not found — build it with:");
            System.err.println("           docker build -t " + IRankFinderProver.IMAGE
                    + " -f solvers/irankfinder.Dockerfile solvers/irankfinder");
        }

        boolean anyResult = false;
        for (Method m : program.getMethods().values()) {
            if (methodFilter != null && !m.getName().equals(methodFilter)) continue;
            anyResult = true;

            TerminationResult result;
            String via;
            switch (backend) {
                case CTI:
                    result = cti.prove(plFile, methodPredicate(m.getName())); via = "cTI"; break;
                case IRANKFINDER:
                    result = proveIrf(irf, itsByMethod, m.getName(), irfAvailable); via = "iRankFinder"; break;
                default: { // PORTFOLIO
                    result = cti.prove(plFile, methodPredicate(m.getName())); via = "cTI";
                    if (result != TerminationResult.TERMINATES && irfAvailable) {
                        TerminationResult r2 = proveIrf(irf, itsByMethod, m.getName(), true);
                        if (r2 == TerminationResult.TERMINATES) { result = r2; via = "iRankFinder"; }
                    }
                }
            }
            System.out.printf("[BCTerm] %s%s : %s  (via %s)%n",
                    m.getName(), m.getSignature(), result, via);
        }

        if (!anyResult) {
            System.err.println("No methods matched"
                    + (methodFilter != null ? " '" + methodFilter + "'" : ""));
            System.exit(1);
        }

        // --- Article-style report (cTI-based), per main-style entry method ---
        if (backend != Backend.IRANKFINDER) {
            for (Method m : program.getMethods().values()) {
                if (methodFilter != null && !m.getName().equals(methodFilter)) continue;
                if (methodFilter == null && !isEntryMethod(m)) continue;
                System.out.println();
                System.out.println("=== Termination report from entry " + m.getName() + " ===");
                System.out.print(TerminationReporter.report(program, plFile, cti, m.getName()));
            }
        }
    }

    /** Builds the method's KoAT ITS, runs iRankFinder; UNKNOWN if unavailable. */
    private static TerminationResult proveIrf(IRankFinderProver irf,
            Map<String, IntegerTransitionSystem> itsByMethod, String method, boolean available) {
        if (!available || itsByMethod == null) return TerminationResult.NOT_AVAILABLE;
        IntegerTransitionSystem its = itsByMethod.get(method);
        if (its == null) return TerminationResult.UNKNOWN;
        try {
            File koat = File.createTempFile("bcterm-" + method + "-", ".koat");
            Files.write(koat.toPath(), KoatPrinter.print(its).getBytes(StandardCharsets.UTF_8));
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

    private static String methodPredicate(String name) {
        return "m_" + name.replaceAll("[^A-Za-z0-9_]", "_");
    }
}
