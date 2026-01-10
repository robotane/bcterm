package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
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
 * Static-method receiver arity is read from the JVM access flags (ACC_STATIC),
 * not guessed from the method name. A {@code static} method not named
 * {@code main} (here {@code StaticTraversal.walk}) must have no {@code this} slot:
 * its first local is the first parameter.
 */
public class StaticTraversalTest {

    private static Program program;
    private static File plFile;

    @BeforeClass
    public static void loadAndExport() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/StaticTraversal.class");
        assumeTrue("StaticTraversal.class must exist (run mvn compile first)", f.exists());
        program = ClassFileImporter.fromFile(f);
        String clp = ClpPlExporter.export(program);
        plFile = File.createTempFile("bcterm-static-", ".pl");
        Files.write(plFile.toPath(), clp.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void staticMethodHasNoReceiverSlot() throws Exception {
        // walk(StaticTraversal) is static with one parameter -> exactly one input
        // local. The clause head must be m_walk(LI0), not m_walk(LI0, LI1).
        String clp = ClpPlExporter.export(program);
        assertTrue("m_walk must have arity 1 (no phantom receiver)",
                clp.contains("m_walk(LI0) :-"));
        assertTrue("m_walk must not get a phantom receiver slot",
                !clp.contains("m_walk(LI0, LI1)"));
    }

    @Test
    public void staticTraversalTerminates() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        BinTermProver prover = new BinTermProver();
        // walk(n) = `while (n != null) n = n.next` terminates only for an ACYCLIC n.
        // Analysed standalone, n is an unconstrained parameter that may be cyclic, so
        // cTI's term-condition for m_walk/1 is 0 (a possibly-cyclic walk is not
        // proved terminating) and the honest verdict is UNKNOWN. (The verdict must
        // match the source predicate's exact
        // arity: cTI also emits an internal binary-unfolding m_walk/2 whose Cond is
        // non-zero — matching it would wrongly report TERMINATES here.)
        assertNotEquals("walk standalone (possibly-cyclic input) must not be proved terminating",
                TerminationResult.TERMINATES, prover.prove(plFile, "m_walk"));
        // main_static builds a fresh acyclic list and calls walk in the acyclic
        // context, so the whole method IS proved terminating.
        assertEquals("main_static", TerminationResult.TERMINATES,
                prover.prove(plFile, "m_main_static"));
    }
}
