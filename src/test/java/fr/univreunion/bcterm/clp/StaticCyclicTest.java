package fr.univreunion.bcterm.clp;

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
 * Audit U3 — static-field laundering in the cyclicity-effect summary. The
 * reaches-parameter abstraction tags a getter that returns a {@code static} field
 * as reaching no parameter; the old {@code applyCall} read "reaches no cyclic
 * parameter ⟹ acyclic", laundering a cyclic structure held in the static into an
 * acyclic one and giving a loop that walks it a finite path length.
 *
 * <p>Fixture {@link fr.univreunion.bcterm.examples.StaticCyclic}: {@code walk}
 * traverses {@code fromStatic()}, which returns a self-looping {@code Node}. The
 * walk diverges and must NOT be proved terminating. The fix tags every reference
 * {@code getstatic} with {@code STATIC_TAINT}, propagated through the return-reach
 * summary, forbidding the acyclic inference.
 */
public class StaticCyclicTest {

    @Test(timeout = 120000)
    public void staticCyclicWalkStaysUnknownViaRati() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        File f = new File("target/classes/fr/univreunion/bcterm/examples/StaticCyclic.class");
        assumeTrue("StaticCyclic.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get("walk");
        File koat = File.createTempFile("bcterm-staticcyclic-walk-", ".koat");
        Files.write(koat.toPath(), KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        assertNotEquals("a loop walking a static-held cyclic structure must NOT be proved terminating",
                TerminationResult.TERMINATES,
                new RatiProver().prove(koat));
    }
}
