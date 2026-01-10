package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.BeforeClass;
import org.junit.Test;

import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Regression for the JDK iterator summaries ({@code JdkSummaries} /
 * {@link fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron#strictlyDecreasingReceiver()}):
 * a {@code for (X x : collection)} over the application's own loaded domain
 * objects is proved terminating via the sound ranking backend (RaTI), the gate's
 * backend. The iterator's {@code next()}-driven measure decreases each turn and,
 * because the body's getters are loaded and analysed pure, survives the loop.
 *
 * <p>Fixture {@link fr.univreunion.bcterm.examples.IteratorAggregation}: loaded as
 * a whole program (outer class + nested {@code LineItem}) so the body's getters are
 * resolved, not treated as unknown external callees.
 *
 * <p>{@code spinHasNext} pins the soundness boundary: it never calls {@code next()},
 * so nothing decreases and it must stay UNKNOWN — the summary proves termination
 * only when the iterator is genuinely advanced.
 */
public class IteratorAggregationTest {

    private static ItsExporter.Result its;

    @BeforeClass
    public static void loadFixture() throws Exception {
        File dir = new File("target/classes/fr/univreunion/bcterm/examples");
        File[] classes = dir.listFiles(
                (d, n) -> n.startsWith("IteratorAggregation") && n.endsWith(".class"));
        assumeTrue("IteratorAggregation classes must exist (run mvn compile first)",
                classes != null && classes.length >= 2);
        File jar = File.createTempFile("bcterm-iteragg-", ".jar");
        jar.deleteOnExit();
        try (JarOutputStream out = new JarOutputStream(new FileOutputStream(jar))) {
            for (File c : classes) {
                out.putNextEntry(new JarEntry(c.getName()));
                try (InputStream in = new FileInputStream(c)) {
                    byte[] buf = new byte[8192];
                    int r;
                    while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                }
                out.closeEntry();
            }
        }
        Program p = ClassFileImporter.fromJar(jar);
        its = ItsExporter.export(p);
    }

    /**
     * Entry location of method {@code name} — keyed by presentation name, which is
     * the bare method name unless an overload forces a signature suffix.
     */
    private static String entry(String name) {
        for (java.util.Map.Entry<String, String> e : its.entryByMethod.entrySet()) {
            String k = e.getKey();
            if (k.equals(name) || k.startsWith(name + "(")) return e.getValue();
        }
        return null;
    }

    private static TerminationResult prove(String name) throws Exception {
        String e = entry(name);
        assertNotNull(name + " must have an ITS entry", e);
        File koat = File.createTempFile("bcterm-iteragg-", ".koat");
        koat.deleteOnExit();
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, e).getBytes(StandardCharsets.UTF_8));
        return new RatiProver().prove(koat);
    }

    /** for-each over loaded domain objects, body calls the app's own getter — TERMINATES. */
    @Test(timeout = 120000)
    public void forEachWithLoadedGetterTerminates() throws Exception {
        assumeTrue("RaTI required", RatiProver.isAvailable());
        assertEquals("for-each calling a loaded pure getter must be proved terminating",
                TerminationResult.TERMINATES, prove("totalCents"));
    }

    /** for-each whose body also calls the whitelisted JDK observer length() — TERMINATES. */
    @Test(timeout = 120000)
    public void forEachWithWhitelistedObserverTerminates() throws Exception {
        assumeTrue("RaTI required", RatiProver.isAvailable());
        assertEquals("for-each calling a loaded getter + a pure JDK observer must terminate",
                TerminationResult.TERMINATES, prove("labelChars"));
    }

    /** Soundness: polling hasNext() without ever advancing must NOT be proved terminating. */
    @Test(timeout = 120000)
    public void hasNextSpinWithoutAdvanceStaysUnknown() throws Exception {
        assumeTrue("RaTI required", RatiProver.isAvailable());
        assertTrue("a loop that never calls next() must stay unproved (sound)",
                prove("spinHasNext") != TerminationResult.TERMINATES);
    }
}
