package fr.univreunion.bcterm;

import java.io.IOException;
import java.io.InputStream;

import fr.univreunion.bcterm.jvm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.Logger;

/**
 * Example from Figure 2 of Spoto, Mesnard, Payet — TOPLAS 2010.
 * Loaded from the compiled ListFig2.class via ClassFileImporter.
 */
public class ListFig2ProgramExample {

    private static final java.util.logging.Logger logger =
            Logger.getLogger(ListFig2ProgramExample.class);

    public static Program createListFig2Program() throws IOException {
        InputStream is = ListFig2ProgramExample.class.getClassLoader()
                .getResourceAsStream("fr/univreunion/bcterm/examples/ListFig2.class");
        if (is == null) {
            throw new IOException(
                    "ListFig2.class not found on classpath — run 'mvn compile' first");
        }
        Program program = ClassFileImporter.fromStream("List", is);
        program.setMainMethodName("main");
        return program;
    }

    public static void main(String[] args) {
        try {
            Program program = createListFig2Program();
            ExampleRunner.run(program);
        } catch (IOException e) {
            logger.severe(() -> "Cannot load ListFig2: " + e.getMessage());
        }
    }
}
