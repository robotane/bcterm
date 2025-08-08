package fr.univreunion.bcterm;

import java.io.IOException;
import java.io.InputStream;

import fr.univreunion.bcterm.jvm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.Logger;

/**
 * Loads the Sharing example from the compiled fr/univreunion/bcterm/examples/Sharing.class
 * (source: src/main/java/fr/univreunion/bcterm/examples/Sharing.java).
 *
 * The class declares two static entry points:
 *   - main_term : acyclic-only construction; expand is called with acyclic receiver
 *                 (paper Figure 15 context). cTI should prove termination.
 *   - main_cycle : builds a cyclic chain d -> e -> d and calls d.expand(c).
 *                  The receiver is cyclic, so the loop in expand semantically
 *                  does not terminate.  Useful to inspect what cTI says when
 *                  the cyclicity of the receiver is not propagated into the
 *                  callee's context-insensitive analysis.
 */
public final class SharingProgramExample {
    private static final java.util.logging.Logger logger = Logger.getLogger(SharingProgramExample.class);

    private SharingProgramExample() { }

    public static Program createSharingProgram() {
        return createSharingProgram(false);
    }

    public static Program createSharingProgram(boolean includeMainCycle) {
        Program program = loadProgram();
        program.setMainMethodName(includeMainCycle ? "main_cycle" : "main_term");
        return program;
    }

    private static Program loadProgram() {
        InputStream is = SharingProgramExample.class.getClassLoader()
                .getResourceAsStream("fr/univreunion/bcterm/examples/Sharing.class");
        if (is == null) {
            throw new IllegalStateException(
                    "Sharing.class not found on classpath — run 'mvn compile' first");
        }
        try {
            return ClassFileImporter.fromStream("Sharing", is);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load Sharing.class: " + e.getMessage(), e);
        }
    }

    public static void main(String[] args) {
        boolean cycle = args.length > 0 && args[0].equals("cycle");
        Program program = createSharingProgram(cycle);
        ExampleRunner.run(program);
    }
}
