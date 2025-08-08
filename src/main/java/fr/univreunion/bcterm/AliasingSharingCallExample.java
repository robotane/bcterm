package fr.univreunion.bcterm;

import java.io.IOException;
import java.io.InputStream;

import fr.univreunion.bcterm.jvm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.Logger;

/**
 * Loads the AliasingSharingCall example from the compiled
 * fr/univreunion/bcterm/examples/AliasingSharingCall.class.
 */
public final class AliasingSharingCallExample {
    private static final java.util.logging.Logger logger = Logger.getLogger(AliasingSharingCallExample.class);

    private AliasingSharingCallExample() { }

    public static Program createAliasingCallProgram() {
        InputStream is = AliasingSharingCallExample.class.getClassLoader()
                .getResourceAsStream("fr/univreunion/bcterm/examples/AliasingSharingCall.class");
        if (is == null) {
            throw new IllegalStateException(
                    "AliasingSharingCall.class not found on classpath — run 'mvn compile' first");
        }
        try {
            Program program = ClassFileImporter.fromStream("AliasingSharingCall", is);
            program.setMainMethodName("main");
            return program;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load AliasingSharingCall.class: " + e.getMessage(), e);
        }
    }

    public static void main(String[] args) {
        Program program = createAliasingCallProgram();
        ExampleRunner.run(program);
    }
}
