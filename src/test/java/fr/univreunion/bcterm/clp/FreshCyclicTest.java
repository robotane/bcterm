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
 * Audit residual U3 — a FRESH self-referential structure returned from a method. The
 * reaches-parameter cyclicity summary tagged {@code makeSelfCyclic}'s result as reaching no
 * parameter, so {@code applyCall} inferred it ACYCLIC, giving a loop that walks it a finite
 * path length — a false TERMINATES (confirmed on both RaTI and iRankFinder, while cTI happened
 * to leave it UNKNOWN). The fix tags each {@code new} site with an allocation identity; a
 * putfield storing a value back into its own fresh object marks that object cyclic, surfaced
 * through the return-reach summary as {@code SELF_CYCLIC} and forbidding the acyclic inference.
 *
 * <p>Fixture {@link fr.univreunion.bcterm.examples.FreshCyclic}: {@code walk} traverses
 * {@code makeSelfCyclic()} ({@code n.next = n}) and diverges → must NOT be proved terminating;
 * {@code walkChain} traverses {@code makeChain()} (two DISTINCT fresh nodes, {@code a.next = b})
 * and terminates → must STAY provable, guarding against over-tagging forward-built structures.
 */
public class FreshCyclicTest {

    private static String koatFor(String method) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/FreshCyclic.class");
        assumeTrue("FreshCyclic.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get(method);
        assumeTrue("entry for " + method + " must exist", entry != null);
        File koat = File.createTempFile("bcterm-freshcyclic-" + method + "-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        return koat.getAbsolutePath();
    }

    @Test(timeout = 120000)
    public void selfCyclicFreshWalkStaysUnknownViaRati() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertNotEquals("a loop walking a freshly-built self-cyclic structure must NOT be proved terminating",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("walk"))));
    }

    @Test(timeout = 120000)
    public void acyclicFreshChainWalkProvedViaRati() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertEquals("a loop walking a freshly-built ACYCLIC chain must stay provably terminating "
                        + "(the self-cycle tag must not over-approximate forward links)",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("walkChain"))));
    }
}
