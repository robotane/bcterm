package fr.univreunion.bcterm.jvm.loader;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import fr.univreunion.bcterm.clp.ClpPlAnalysisPipeline;
import fr.univreunion.bcterm.clp.ClpPlExporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.GenerationOptions;
import junit.framework.TestCase;

/**
 * Golden-file tests for {@link ClassFileImporter} + full CLP pipeline.
 *
 * Each test:
 *   1. Loads a real compiled .class from src/test/java/fixtures/ via the classloader.
 *   2. Imports it with ClassFileImporter.
 *   3. Runs the full CLP(PL) analysis pipeline.
 *   4. Compares the generated .pl with a golden file in src/test/resources/golden/.
 *
 * On the first run the golden file is created automatically.
 * To regenerate, delete the golden file and re-run the test.
 */
public class ClassFileImporterGoldenTest extends TestCase {

    private static final Path GOLDEN_DIR = Paths.get("src/test/resources/golden");

    // -----------------------------------------------------------------------
    // Tests
    // -----------------------------------------------------------------------

    public void testSharingGolden() throws Exception {
        assertMatchesGolden("Sharing",
                "fr/univreunion/bcterm/examples/Sharing.class");
    }

    public void testLinkedListGolden() throws Exception {
        assertMatchesGolden("LinkedList",
                "fr/univreunion/bcterm/examples/LinkedList.class");
    }

    public void testAliasingCallGolden() throws Exception {
        assertMatchesGolden("AliasingCall",
                "fr/univreunion/bcterm/examples/AliasingCall.class");
    }

    public void testAliasingSharingCallGolden() throws Exception {
        assertMatchesGolden("AliasingSharingCall",
                "fr/univreunion/bcterm/examples/AliasingSharingCall.class");
    }

    // -----------------------------------------------------------------------
    // Helper
    // -----------------------------------------------------------------------

    private void assertMatchesGolden(String programName, String classResource)
            throws Exception {
        InputStream is = getClass().getClassLoader().getResourceAsStream(classResource);
        assertNotNull("Class resource not found on classpath: " + classResource, is);

        Program program = ClassFileImporter.fromStream(programName, is);
        assertFalse("No methods imported from " + classResource,
                program.getMethods().isEmpty());

        String actual = GenerationOptions.withoutMemoryGraphs(() -> {
            ClpPlAnalysisPipeline.runPreliminaryAnalyses(program);
            return ClpPlExporter.toProlog(program);
        });

        Path golden = GOLDEN_DIR.resolve(programName + ".pl");
        if (!Files.exists(golden)) {
            Files.createDirectories(GOLDEN_DIR);
            Files.writeString(golden, actual);
            System.out.println("[GOLDEN] Created: " + golden);
        } else {
            assertEquals(
                    "CLP output for " + programName + " differs from golden file " + golden,
                    Files.readString(golden), actual);
        }
    }
}
