package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.IRankFinderProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * End-to-end check of the whole-program ITS pivot + iRankFinder backend on
 * Example 5 ({@code Exc}). The path-length analyses build one (non-inlined,
 * inter-procedurally connected) integer transition system, {@link KoatPrinter}
 * renders the part reachable from a method in KoAT format, and iRankFinder
 * synthesises ranking functions — proving cases a single affine ranking cannot (the
 * constant-bounded up-counter of {@code main_exc}), and, crucially, <em>not</em>
 * proving the genuinely non-terminating ones (a divergent callee is a
 * non-terminating ITS path, not a havoced no-op).
 */
public class ItsExportTest {

    private static Program load() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/Exc.class");
        assumeTrue("Exc.class must exist (run mvn compile first)", f.exists());
        return ClassFileImporter.fromFile(f);
    }

    private static File koatFile(ItsExporter.Result its, String method) throws Exception {
        File pl = File.createTempFile("bcterm-its-", ".koat");
        String entry = its.entryByMethod.get(method);
        Files.write(pl.toPath(), KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        return pl;
    }

    private static TerminationResult prove(String method) throws Exception {
        return new IRankFinderProver().prove(koatFile(ItsExporter.export(load()), method));
    }

    /** The ITS builds and prints valid KoAT for a try/catch loop method. */
    @Test(timeout = 60000)
    public void exportsKoatForExcMethods() throws Exception {
        ItsExporter.Result its = ItsExporter.export(load());
        String entry = its.entryByMethod.get("main_exc_var");
        assertNotNull("main_exc_var must have an entry location", entry);
        String koat = KoatPrinter.print(its.its, entry);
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
        assertEquals(TerminationResult.TERMINATES, prove("main_exc_var"));
    }

    /**
     * The headline: {@code main_exc} is the constant-bounded up-counter
     * ({@code i += 2; i < 20}) that needs a ranking engine. iRankFinder synthesises
     * {@code 19 - i} and proves it — a verdict a single affine level mapping leaves UNKNOWN.
     */
    @Test(timeout = 120000)
    public void boundedUpCounterTerminatesViaIRankFinder() throws Exception {
        assumeTrue("iRankFinder image required", IRankFinderProver.isAvailable());
        assertEquals("iRankFinder lifts cTI's constant-bound ranking limit",
                TerminationResult.TERMINATES, prove("main_exc"));
    }

    /**
     * Soundness: {@code main_exc_param}'s receiver is a parameter (possibly null),
     * so the catch edge re-enters the loop without decrementing — a genuine
     * apparent non-termination that must NOT be proved terminating.
     */
    @Test(timeout = 120000)
    public void possiblyNullReceiverIsNotProved() throws Exception {
        assumeTrue("iRankFinder image required", IRankFinderProver.isAvailable());
        assertTrue("possibly-null receiver must stay unproved (sound)",
                prove("main_exc_param") != TerminationResult.TERMINATES);
    }
}
