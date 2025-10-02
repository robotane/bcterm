package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

import org.junit.Test;

import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.IRankFinderProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * End-to-end check of the ITS pivot + iRankFinder backend on Example 5
 * ({@code Exc}). The path-length analyses build a (non-inlined) integer
 * transition system per method, {@link KoatPrinter} renders it in KoAT format,
 * and iRankFinder synthesises ranking functions — proving cases cTI's affine
 * ranking cannot (the constant-bounded up-counter of {@code main_exc}).
 */
public class ItsExportTest {

    private static Program load() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/Exc.class");
        assumeTrue("Exc.class must exist (run mvn compile first)", f.exists());
        return ClassFileImporter.fromFile(f);
    }

    private static File koatFile(IntegerTransitionSystem its) throws Exception {
        File pl = File.createTempFile("bcterm-its-", ".koat");
        Files.write(pl.toPath(), KoatPrinter.print(its).getBytes(StandardCharsets.UTF_8));
        return pl;
    }

    /** The ITS builds and prints valid KoAT for a try/catch loop method. */
    @Test(timeout = 60000)
    public void exportsKoatForExcMethods() throws Exception {
        Map<String, IntegerTransitionSystem> its = ItsExporter.export(load());
        IntegerTransitionSystem m = its.get("main_exc_var");
        assertNotNull("main_exc_var must export an ITS", m);
        String koat = KoatPrinter.print(m);
        assertTrue(koat.contains("(GOAL COMPLEXITY)"));
        assertTrue(koat.contains("(VAR"));
        assertTrue(koat.contains("(RULES"));
    }

    /**
     * Sanity: the pruned down-counter {@code main_exc_var} (catch edge removed
     * because {@code e = new Exc()} is non-null) TERMINATES via iRankFinder — the
     * ITS path agrees with cTI on a case both can do.
     */
    @Test(timeout = 120000)
    public void downCounterTerminatesViaIRankFinder() throws Exception {
        assumeTrue("iRankFinder image required", IRankFinderProver.isAvailable());
        IntegerTransitionSystem m = ItsExporter.export(load()).get("main_exc_var");
        assertEquals(TerminationResult.TERMINATES, new IRankFinderProver().prove(koatFile(m)));
    }

    /**
     * The headline: {@code main_exc} is the constant-bounded up-counter
     * ({@code i += 2; i < 20}) that cTI cannot rank (an increasing counter with a
     * literal bound). iRankFinder synthesises {@code 19 - i} and proves it —
     * a verdict the cTI backend reports UNKNOWN.
     */
    @Test(timeout = 120000)
    public void boundedUpCounterTerminatesViaIRankFinder() throws Exception {
        assumeTrue("iRankFinder image required", IRankFinderProver.isAvailable());
        IntegerTransitionSystem m = ItsExporter.export(load()).get("main_exc");
        assertEquals("iRankFinder lifts cTI's constant-bound ranking limit",
                TerminationResult.TERMINATES, new IRankFinderProver().prove(koatFile(m)));
    }
}
