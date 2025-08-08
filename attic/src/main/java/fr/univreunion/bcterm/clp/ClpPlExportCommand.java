package fr.univreunion.bcterm.clp;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import fr.univreunion.bcterm.AliasingCallExample;
import fr.univreunion.bcterm.AliasingSharingCallExample;
import fr.univreunion.bcterm.LinkedListProgramExample;
import fr.univreunion.bcterm.ListFig2ProgramExample;
import fr.univreunion.bcterm.SharingProgramExample;
import fr.univreunion.bcterm.jvm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.ProverRegistry;
import fr.univreunion.bcterm.solver.TerminationProver;
import fr.univreunion.bcterm.solver.TerminationResult;
import fr.univreunion.bcterm.util.GenerationOptions;

/**
 * CLP(PL)-only command-line entry point.
 *
 * It runs the analyses needed by {@link ClpPlExporter} and writes only the .pl
 * artifact. DOT and PNG generation remains the responsibility of ExampleRunner.
 */
public final class ClpPlExportCommand {
    private static final Map<String, Supplier<Program>> PROGRAMS = programs();

    private ClpPlExportCommand() {
    }

    /**
     * Usage:
     * <pre>
     *   bcterm sharing                             # built-in example
     *   bcterm --class Foo.class                   # import from .class file
     *   bcterm --class Foo.class --solver binterm  # import + prove termination
     *   bcterm sharing --solver swipl              # validate CLP(Q) syntax
     * </pre>
     * Available solvers: binterm, swipl.
     */
    public static void main(String[] args) {
        String classPath  = null;
        String program    = null;
        String solverName = null;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--class":
                    if (i + 1 < args.length) classPath = args[++i];
                    break;
                case "--solver":
                    if (i + 1 < args.length) solverName = args[++i];
                    break;
                case "--help": case "-h":
                    printHelp();
                    return;
                default:
                    program = args[i];
            }
        }

        Program p;
        try {
            if (classPath != null) {
                p = ClassFileImporter.fromFile(new File(classPath));
            } else {
                String name = program != null ? program.toLowerCase(Locale.ROOT) : "sharing";
                Supplier<Program> factory = PROGRAMS.get(name);
                if (factory == null) {
                    System.err.println("Unknown program '" + name + "'. Available: " + PROGRAMS.keySet());
                    System.err.println("Or use: --class <path/to/File.class>");
                    System.exit(1);
                    return;
                }
                p = factory.get();
            }
        } catch (IOException e) {
            System.err.println("Cannot import: " + e.getMessage());
            System.exit(1);
            return;
        }

        File plFile = export(p);
        System.out.println("Generated: " + plFile.getPath());

        if (solverName != null) {
            runSolver(solverName, plFile, p);
        }
    }

    private static void runSolver(String solverName, File plFile, Program program) {
        TerminationProver prover = ProverRegistry.get(solverName);
        if (prover == null) {
            System.err.println("Unknown solver '" + solverName
                    + "'. Available: " + ProverRegistry.names());
            System.exit(1);
            return;
        }
        // Determine the main predicate name from the program's main method
        String mainPredicate = "m_" + program.getMainMethodName()
                .toLowerCase(Locale.ROOT).replace("<", "").replace(">", "");
        System.out.println("Running " + prover.name() + " on " + plFile.getName()
                + " (entry: " + mainPredicate + ") ...");
        TerminationResult result = prover.prove(plFile, mainPredicate);
        System.out.println("Result: " + result);
        if (result == TerminationResult.NOT_AVAILABLE) {
            System.err.println("Solver not found. See README for installation instructions.");
        }
    }

    private static void printHelp() {
        System.out.println("BCTerm — Java Bytecode Termination Analyser");
        System.out.println();
        System.out.println("Usage:");
        System.out.println("  bcterm [program]                    analyse built-in example");
        System.out.println("  bcterm --class <File.class>         import and analyse .class file");
        System.out.println("  bcterm [program] --solver <name>    analyse + run termination prover");
        System.out.println();
        System.out.println("Built-in programs: " + PROGRAMS.keySet());
        System.out.println("Solvers:           " + ProverRegistry.names());
        System.out.println();
        System.out.println("Solver configuration:");
        System.out.println("  binterm : uses cTI from solvers/cti/src/ (auto-detected after submodule init)");
        System.out.println("            or set CTI_DIR=/path/to/cti/src  (needs swipl on PATH or SWIPL=...)");
        System.out.println("  swipl   : set SWIPL=/path/to/swipl  (or have it on PATH)");
    }

    public static File export(Program program) {
        return GenerationOptions.withoutMemoryGraphs(() -> {
            ClpPlAnalysisPipeline.runPreliminaryAnalyses(program);
            return ClpPlExporter.saveToFile(program);
        });
    }

    private static Map<String, Supplier<Program>> programs() {
        Map<String, Supplier<Program>> result = new LinkedHashMap<>();
        result.put("sharing", SharingProgramExample::createSharingProgram);
        result.put("linkedlist", LinkedListProgramExample::createLinkedListProgram);
        result.put("aliasingcall", AliasingCallExample::createAliasingCallProgram);
        result.put("aliasingsharingcall", AliasingSharingCallExample::createAliasingCallProgram);
        result.put("list", () -> {
            try { return ListFig2ProgramExample.createListFig2Program(); }
            catch (IOException e) { throw new RuntimeException(e); }
        });
        return result;
    }
}
