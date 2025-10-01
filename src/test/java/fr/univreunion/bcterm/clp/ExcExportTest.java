package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Exception support — Example 5 of Spoto-Mesnard-Payet TOPLAS 2010 (Figure 3,
 * {@code Exc.main}). The importer builds exceptional edges from each throwing
 * instruction in a {@code try} region to the handler block, whose entry resets
 * the operand stack to the single caught exception ({@code catch}).
 */
public class ExcExportTest {

    private static Program load() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/Exc.class");
        assumeTrue("Exc.class must exist (run mvn compile first)", f.exists());
        return ClassFileImporter.fromFile(f);
    }

    /**
     * A method with a {@code try/catch} must import and export without crashing —
     * the handler block (dead before exceptional edges were wired) is now reachable
     * and carries the {@code catch} stack reset.
     */
    @Test(timeout = 60000)
    public void mainExcExportsWithoutCrashing() throws Exception {
        Program p = load();
        String clp = ClpPlExporter.export(p);
        assertTrue("export must produce the try/catch method", clp.contains("m_main_exc"));
    }

    /**
     * Soundness guard. The {@code catch} re-enters the loop without advancing the
     * counter ({@code i += 2} is skipped on the exceptional path), so there is an
     * apparent infinite loop through the handler. Without a null-pointer analysis
     * to prune the (here impossible) NPE edge, termination must NOT be proved —
     * exactly the situation TOPLAS 2010 §5 describes. Before exceptional edges were
     * modelled the handler was dead code and the loop was wrongly provable.
     */
    @Test(timeout = 60000)
    public void mainExcStaysUnknownViaApparentCatchLoop() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        Program p = load();
        File pl = File.createTempFile("bcterm-exc-", ".pl");
        Files.write(pl.toPath(), ClpPlExporter.export(p).getBytes(StandardCharsets.UTF_8));
        assertNotEquals("apparent catch-loop must keep main_exc UNKNOWN (sound)",
                TerminationResult.TERMINATES,
                new BinTermProver().prove(pl, "m_main_exc"));
    }
}
