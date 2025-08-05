package fr.univreunion.bcterm;

import java.io.IOException;
import java.io.InputStream;

import fr.univreunion.bcterm.jvm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.Logger;

/**
 * Loads the Sharing example from the compiled .class via ClassFileImporter
 * and runs the standard pipeline. Outputs land in generated/SharingFromClass/,
 * making them easy to compare side-by-side with the hand-built CFGs produced
 * by SharingProgramExample (which writes to generated/Sharing/).
 */
public class SharingFromClassExample {

    private static final java.util.logging.Logger logger =
            Logger.getLogger(SharingFromClassExample.class);

    public static Program createSharingFromClass() throws IOException {
        InputStream is = SharingFromClassExample.class.getClassLoader()
                .getResourceAsStream("fr/univreunion/bcterm/examples/Sharing.class");
        if (is == null) {
            throw new IOException(
                    "Sharing.class not found on classpath — run 'mvn compile' first");
        }
        Program program = ClassFileImporter.fromStream("SharingFromClass", is);
        program.setMainMethodName("main_term");
        return program;
    }

    public static void main(String[] args) {
        try {
            Program program = createSharingFromClass();
            ExampleRunner.run(program);
        } catch (IOException e) {
            logger.severe(() -> "Cannot load Sharing: " + e.getMessage());
        }
    }
}
