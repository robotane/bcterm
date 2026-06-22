package fr.univreunion.bcterm.solver;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.util.Arrays;

import org.junit.Test;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;

/**
 * End-to-end check of the non-termination realizability certificate
 * ({@link NonTermRealizability} via {@link RatiProver#certifiesNonTermination}): a
 * program-level NONTERMINATES is granted only for an all-EXACT, stationary recurrent
 * witness reached from a concrete entry, and refused otherwise. Runs RaTI in-process
 * on the exported ITS of {@link fr.univreunion.bcterm.examples.NonTermShapes}.
 */
public class NonTermRealizabilityTest {

    private static ItsExporter.Result its() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/NonTermShapes.class");
        assumeTrue("NonTermShapes.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        return ItsExporter.export(p);
    }

    private static boolean certifies(ItsExporter.Result its, String method) {
        String entry = its.entryByMethod.get(method);
        assertTrue("no entry functor for " + method + " (have " + its.entryByMethod.keySet() + ")",
                entry != null);
        return new RatiProver().certifiesNonTermination(its.its, entry);
    }

    /** Stationary no-progress loop ({@code while (i == 0) {}}): diverges for i = 0,
     *  the cycle is EXACT and stationary → a sound program-level NONTERMINATES. */
    @Test(timeout = 120000)
    public void stuckIsCertifiedNonTerminating() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertTrue("stationary EXACT infinite loop must be certified non-terminating",
                certifies(its(), "stuck"));
    }

    /** A this-rooted int field is a stable ghost = a free existential input; the loop
     *  diverges for a receiver with the field positive → soundly certified. */
    @Test(timeout = 120000)
    public void fieldLoopIsCertifiedViaExistentialInput() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertTrue("promoted stable field = existential input; loop must be certified",
                certifies(its(), "fieldLoop"));
    }

    /** A terminating down-counter must never be certified non-terminating (the
     *  cycle is not stationary, and RaTI ranks it anyway). */
    @Test(timeout = 120000)
    public void terminatingDownCounterIsNotCertified() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertFalse("a terminating loop must NOT be certified non-terminating",
                certifies(its(), "down"));
    }

    /** A division guard is LOSSY (range envelope): even were the ITS non-terminating,
     *  the witness cycle is not all-EXACT, so certification must be refused. */
    @Test(timeout = 120000)
    public void divisionGuardIsNotCertified() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertFalse("a LOSSY (division) block must block non-termination certification",
                certifies(its(), "divGuard"));
    }

    /** Bounded-step parser: identity and integer-constant resets pass; an arithmetic
     *  update or a copy from another formal fails. */
    @Test
    public void stationarityParserRecognisesIdentity() {
        assertTrue(NonTermRealizability.isStationary(Arrays.asList("LI0' = LI0", "SI0' = SI0")));
        assertTrue(NonTermRealizability.isStationary(java.util.Collections.<String>emptyList()));
        // Constant resets (bytecode stack discipline) are bounded → still sound.
        assertTrue(NonTermRealizability.isStationary(Arrays.asList("LI0' = LI0", "SI0' = 0", "LI1' = -1")));
        assertFalse(NonTermRealizability.isStationary(Arrays.asList("LI0' = LI0 - 1")));
        assertFalse(NonTermRealizability.isStationary(Arrays.asList("LI0' = LI1")));
    }
}
