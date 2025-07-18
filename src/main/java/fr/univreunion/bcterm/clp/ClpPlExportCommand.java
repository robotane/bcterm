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
import fr.univreunion.bcterm.SharingProgramExample;
import fr.univreunion.bcterm.jvm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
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
     *   ClpPlExportCommand sharing          # built-in example
     *   ClpPlExportCommand --class Foo.class  # import from .class file
     * </pre>
     */
    public static void main(String[] args) {
        if (args.length >= 2 && "--class".equals(args[0])) {
            File classFile = new File(args[1]);
            try {
                Program program = ClassFileImporter.fromFile(classFile);
                File output = export(program);
                System.out.println(output.getPath());
            } catch (IOException e) {
                throw new RuntimeException("Cannot import " + args[1] + ": " + e.getMessage(), e);
            }
            return;
        }

        String programName = args.length == 0 ? "sharing" : args[0].toLowerCase(Locale.ROOT);
        Supplier<Program> factory = PROGRAMS.get(programName);
        if (factory == null) {
            throw new IllegalArgumentException("Unknown program '" + programName
                    + "'. Available programs: " + PROGRAMS.keySet()
                    + "\nOr use: --class <path/to/File.class>");
        }

        File output = export(factory.get());
        System.out.println(output.getPath());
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
        return result;
    }
}
