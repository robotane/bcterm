package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;

import fr.univreunion.bcterm.clp.ClpPlExporter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.TerminationReporter;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * BCTerm pipeline entry point.
 *
 * <p>Pipeline (Def 53 of Spoto-Mesnard-Payet TOPLAS 2010):
 * <pre>
 *   .class file → ClassFileImporter → Program
 *               → CLP(PL) compilation (six clause families, incl. divergent call #6)
 *               → BinTermProver (cTI) → TERMINATES / UNKNOWN per method
 * </pre>
 *
 * <p>Usage: {@code bcterm <path/to/Example.class> [method_name]}
 *
 * <p>If {@code method_name} is omitted, all methods are analysed in turn.
 * If cTI is not available, the CLP source is still written to a .pl file
 * next to the .class file and the path is printed.
 */
public final class Main {

    private Main() {}

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            System.err.println("Usage: bcterm <path/to/Example.class> [method_name]");
            System.exit(64);
        }
        File classFile = new File(args[0]);
        if (!classFile.isFile()) {
            System.err.println("Not a regular file: " + classFile);
            System.exit(66);
        }

        Program program = ClassFileImporter.fromFile(classFile);

        // --- CLP(PL) export ---
        String clp = ClpPlExporter.export(program);
        File plFile = plFileFor(classFile);
        try (PrintWriter pw = new PrintWriter(plFile)) { pw.print(clp); }
        System.out.println("[BCTerm] CLP(PL) written to: " + plFile.getAbsolutePath());

        // --- Prover invocation ---
        BinTermProver prover = new BinTermProver();
        String filterMethod = args.length > 1 ? args[1] : null;

        boolean anyResult = false;
        for (Method m : program.getMethods().values()) {
            if (filterMethod != null && !m.getName().equals(filterMethod)) continue;
            String pred = methodPredicate(m.getName());
            TerminationResult result = prover.prove(plFile, pred);
            System.out.printf("[%s] %s%s : %s%n",
                    prover.name(), m.getName(), m.getSignature(), result);
            anyResult = true;
        }

        if (!anyResult) {
            System.err.println("No methods matched" + (filterMethod != null ? " '" + filterMethod + "'" : ""));
            System.exit(1);
        }

        // --- Article-style report (Spoto-Mesnard-Payet TOPLAS 2010, §2) ---
        // For each chosen entry method, classify every reachable method as
        // terminating / introducing / inheriting non-termination.
        for (Method m : program.getMethods().values()) {
            if (filterMethod != null && !m.getName().equals(filterMethod)) continue;
            if (filterMethod == null && !isEntryMethod(m)) continue;
            System.out.println();
            System.out.println("=== Termination report from entry " + m.getName() + " ===");
            System.out.print(TerminationReporter.report(program, plFile, prover, m.getName()));
        }
    }

    /** Entry candidates for the report when no method is specified: {@code main}-style methods. */
    private static boolean isEntryMethod(Method m) {
        return m.isStatic() && m.getName().startsWith("main");
    }

    private static File plFileFor(File classFile) {
        String name = classFile.getName();
        String base = name.endsWith(".class") ? name.substring(0, name.length() - 6) : name;
        return new File(classFile.getParentFile(), base + ".pl");
    }

    private static String methodPredicate(String name) {
        // Matches ClpPlRelationBuilder's sanitise() logic
        return "m_" + name.replaceAll("[^A-Za-z0-9_]", "_");
    }
}
