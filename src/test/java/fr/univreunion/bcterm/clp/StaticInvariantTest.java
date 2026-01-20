package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Loop bounded by a static int field. {@code getstatic} of an int has no path length,
 * so each read was a fresh free value — the ceiling {@code i < BOUND} carried no stable
 * bound and the loop was non-rankable (UNKNOWN, sound but imprecise; this is the one
 * shape cTI "won" on the TPDB corpus, via KnapsackDP). When the field is provably not
 * written during the method (nor by any in-program callee), it is hoisted to a captured
 * invariant local, recovering the rank {@code BOUND - i}.
 *
 * <p>{@link fr.univreunion.bcterm.examples.StaticBoundLoop#bounded} must become provable;
 * {@link fr.univreunion.bcterm.examples.StaticBoundLoop#mutatingBound} mutates the field
 * inside the loop and diverges, so it must STAY UNKNOWN — the write-stability gate is what
 * keeps the hoisting sound.
 */
public class StaticInvariantTest {

    private static String koatFor(String fixture, String method) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/" + fixture + ".class");
        assumeTrue(fixture + ".class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get(method);
        assumeTrue("entry for " + method + " must exist", entry != null);
        File koat = File.createTempFile("bcterm-staticinv-" + fixture + "-" + method + "-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        return koat.getAbsolutePath();
    }

    @Test(timeout = 120000)
    public void unmutatedStaticBoundBecomesProvableViaRati() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertEquals("a counter loop whose ceiling is an unmutated static field must be provable "
                        + "(the field is a loop-invariant once hoisted to a captured local)",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("StaticBoundLoop", "bounded"))));
    }

    @Test(timeout = 120000)
    public void mutatedStaticBoundStaysUnknownViaRati() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertNotEquals("a loop that mutates its static ceiling every iteration genuinely diverges and "
                        + "must NOT be proved terminating — the write-stability gate must forbid hoisting",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("StaticBoundLoop", "mutatingBound"))));
    }
}
