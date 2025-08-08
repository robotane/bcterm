package fr.univreunion.bcterm;

import java.io.IOException;
import java.io.InputStream;

import fr.univreunion.bcterm.jvm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.Logger;

/**
 * Loads the LinkedList example from the compiled
 * fr/univreunion/bcterm/examples/LinkedList.class.
 */
public final class LinkedListProgramExample {
    private static final java.util.logging.Logger logger = Logger.getLogger(LinkedListProgramExample.class);

    private LinkedListProgramExample() { }

    public static Program createLinkedListProgram() {
        InputStream is = LinkedListProgramExample.class.getClassLoader()
                .getResourceAsStream("fr/univreunion/bcterm/examples/LinkedList.class");
        if (is == null) {
            throw new IllegalStateException(
                    "LinkedList.class not found on classpath — run 'mvn compile' first");
        }
        try {
            Program program = ClassFileImporter.fromStream("List", is);
            program.setMainMethodName("main");
            return program;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load LinkedList.class: " + e.getMessage(), e);
        }
    }

    public static void main(String[] args) {
        Program program = createLinkedListProgram();
        ExampleRunner.run(program);
    }
}
