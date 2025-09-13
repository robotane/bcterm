package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.BeforeClass;
import org.junit.Test;

import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Def 50/51 callee return summary: a caller that traverses the result of a
 * <em>recursive</em> value-returning method is ranked once the inductive
 * {@code RET ≤ len(this)} bound is injected at the recursive call site.
 */
public class RecReturnTraversalTest {

    private static File plFile;

    @BeforeClass
    public static void loadAndExport() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/RecReturnTraversal.class");
        assumeTrue("RecReturnTraversal.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        String clp = ClpPlExporter.export(p);
        plFile = File.createTempFile("bcterm-recreturn-", ".pl");
        Files.write(plFile.toPath(), clp.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void traversingARecursiveReturnTerminates() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        BinTermProver prover = new BinTermProver();
        // walkDropped walks the result of the recursive drop(); the injected
        // summary RET <= len(this) makes the while loop rankable.
        assertEquals("main_walk", TerminationResult.TERMINATES,
                prover.prove(plFile, "m_main_walk"));
    }

    @Test
    public void cyclicWalkIsNotProvedTerminating() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        BinTermProver prover = new BinTermProver();
        // Soundness guard: a cyclic chain makes both drop() and the walk diverge;
        // the (still sound) summary must NOT let cTI prove termination here.
        assertNotEquals("main_walk_cyclic must not be proved terminating",
                TerminationResult.TERMINATES,
                prover.prove(plFile, "m_main_walk_cyclic"));
    }
}
