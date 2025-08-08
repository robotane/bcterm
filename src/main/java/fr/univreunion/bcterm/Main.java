package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;

import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;

/**
 * BCTerm pipeline entry point.
 *
 * <p>Target pipeline (Phase 6):
 * <pre>
 *   .class file → ClassFileImporter → Program
 *               → preliminary analyses (Sharing, Cyclicity, Aliasing)
 *               → PathLength denotational analysis
 *               → CLP(PL) compilation (Def 53 of Spoto-Mesnard-Payet TOPLAS 2010)
 *               → BinTermProver → TERMINATES / UNKNOWN
 * </pre>
 *
 * <p>In Phase 0 the binary only imports the .class file and prints the parsed
 * program; subsequent phases plug their analyses into this command.
 */
public final class Main {

    private Main() {}

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            System.err.println("Usage: bcterm <path/to/Example.class>");
            System.exit(64);
        }
        File classFile = new File(args[0]);
        if (!classFile.isFile()) {
            System.err.println("Not a regular file: " + classFile);
            System.exit(66);
        }
        Program program = ClassFileImporter.fromFile(classFile);
        System.out.println(program);
        // TODO Phase 1+: run analyses, emit CLP, invoke prover.
    }
}
