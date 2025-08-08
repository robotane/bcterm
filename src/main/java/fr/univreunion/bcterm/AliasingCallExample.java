package fr.univreunion.bcterm;

import java.io.IOException;
import java.io.InputStream;

import fr.univreunion.bcterm.jvm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.Logger;

/**
 * Loads the AliasingCall example from the compiled
 * fr/univreunion/bcterm/examples/AliasingCall.class.
 */
public final class AliasingCallExample {
    private static final java.util.logging.Logger logger = Logger.getLogger(AliasingCallExample.class);

    private AliasingCallExample() { }

    public static Program createAliasingCallProgram() {
        InputStream is = AliasingCallExample.class.getClassLoader()
                .getResourceAsStream("fr/univreunion/bcterm/examples/AliasingCall.class");
        if (is == null) {
            throw new IllegalStateException(
                    "AliasingCall.class not found on classpath — run 'mvn compile' first");
        }
        try {
            Program program = ClassFileImporter.fromStream("AliasingCall", is);
            program.setMainMethodName("main");
            return program;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load AliasingCall.class: " + e.getMessage(), e);
        }
    }

    public static void main(String[] args) {
        Program program = createAliasingCallProgram();
        ExampleRunner.run(program);
    }
}
