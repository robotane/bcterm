package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;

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
}
