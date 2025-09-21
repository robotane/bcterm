package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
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
 * Regression guard: exporting integer-counter loops must TERMINATE. An int loop
 * uses {@code iinc} (now imported) and single-operand compare-to-zero branches
 * (IFLT/IFLE/IFGT/IFGE). When those branches were unsupported their operand was
 * left on the abstract stack; combined with the type analysis's unbounded
 * stack-length join that made the export loop forever (hang). The {@code timeout}
 * turns any such regression into a failing test rather than a stuck build.
 */
public class IntLoopExportTest {

    @Test(timeout = 60000)
    public void intLoopExportTerminates() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        String clp = ClpPlExporter.export(p);
        assertTrue("export must produce the counter-loop methods",
                clp.contains("m_main_count_up") && clp.contains("m_main_count_down"));
    }

    /**
     * Down-counter {@code for (i = n; i > 0; i--)} terminates: the IFGT/IFLE guard
     * carries {@code i > 0} (path-length {@code ≥ 1}) onto the loop edge and
     * {@code iinc -1} decreases it, giving a well-founded measure.
     */
    @Test(timeout = 60000)
    public void downCounterTerminates() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        File pl = File.createTempFile("bcterm-intloop-", ".pl");
        Files.write(pl.toPath(), ClpPlExporter.export(p).getBytes(StandardCharsets.UTF_8));
        assertEquals("down-counter for(i=n;i>0;i--) must terminate",
                TerminationResult.TERMINATES,
                new BinTermProver().prove(pl, "m_main_count_down"));
    }
}
