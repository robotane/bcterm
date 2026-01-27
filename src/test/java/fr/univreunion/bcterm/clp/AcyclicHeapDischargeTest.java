package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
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
 * Whole-program acyclic-heap discharge (Family A). A list
 * traversal {@code while (p != null) p = p.next} over a reference <em>input</em> (a
 * parameter or field) is rankable only when the {@code getfield} spine decrease is
 * strict (Def 37), which needs the receiver proven acyclic. For a method rooted at
 * its OWN entry — an externally-callable {@code find}/{@code size} — the input shape
 * is unknown, so the decrease stayed non-strict and the loop was UNKNOWN.
 *
 * <p>{@link CyclicityEffects} now exposes a whole-program {@code buildsCyclicHeap}
 * flag: when no method anywhere closes a self-cycle on a fresh object, NO cyclic
 * structure can exist, so every reference input is acyclic and the decrease is
 * strict. {@link ItsExporter} seeds the reference inputs non-cyclic under that flag.
 *
 * <p>The discriminator is the <em>program</em>, not the loop: the identical param-walk
 * is provable in {@link fr.univreunion.bcterm.examples.ListWalkProbe} (no cycle built
 * anywhere) but must stay UNKNOWN in {@link fr.univreunion.bcterm.examples.FreshCyclic}
 * (whose {@code makeSelfCyclic} closes {@code n.next = n}, so a caller could pass the
 * cyclic node). The pre-existing precision/soundness fixtures of FreshCyclic must be
 * unaffected — the discharge only ever <em>relaxes</em> a cycle-free program.
 */
public class AcyclicHeapDischargeTest {

    private static TerminationResult prove(String className, String method) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/" + className + ".class");
        assumeTrue(className + ".class must exist (run mvn compile first)", f.exists());
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get(method);
        assumeTrue("entry for " + method + " must exist", entry != null);
        File koat = File.createTempFile("bcterm-acyclicheap-" + method + "-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        return new RatiProver().prove(koat);
    }

    // --- positive: a cycle-free program discharges the input shape to acyclic ---

    @Test(timeout = 120000)
    public void paramWalkInAcyclicProgramIsProvable() throws Exception {
        assertEquals("walking a parameter list in a program that never builds a cycle "
                        + "must be provable (input acyclic ⇒ strict getfield decrease)",
                TerminationResult.TERMINATES, prove("ListWalkProbe", "walkParam"));
    }

    @Test(timeout = 120000)
    public void fieldWalkInAcyclicProgramIsProvable() throws Exception {
        assertEquals("walking a field-held list in a program that never builds a cycle "
                        + "must be provable",
                TerminationResult.TERMINATES, prove("ListWalkProbe", "walkField"));
    }

    // --- negative: a program that builds a self-cycle keeps the input shape unknown ---

    @Test(timeout = 120000)
    public void paramWalkInCyclicProgramStaysUnknown() throws Exception {
        // The SAME loop as ListWalkProbe.walkParam, but FreshCyclic.makeSelfCyclic
        // closes n.next = n, so buildsCyclicHeap is set and the parameter is NOT seeded
        // acyclic: a caller could pass the cyclic node, so the verdict must be UNKNOWN.
        assertEquals("a param-walk in a program that builds a self-cycle must stay UNKNOWN "
                        + "(soundness barrier of the acyclic-heap discharge)",
                TerminationResult.UNKNOWN, prove("FreshCyclic", "walkParam"));
    }

    // --- no regression on FreshCyclic's existing soundness/precision fixtures ---

    @Test(timeout = 120000)
    public void freshSelfCycleWalkStaysUnknown() throws Exception {
        assertEquals("walking a fresh self-cyclic structure must stay UNKNOWN (audit U3)",
                TerminationResult.UNKNOWN, prove("FreshCyclic", "walk"));
    }

    @Test(timeout = 120000)
    public void freshAcyclicChainWalkStaysProvable() throws Exception {
        assertEquals("walking a fresh acyclic two-node chain must stay provable "
                        + "(the discharge must not perturb the local-build precision)",
                TerminationResult.TERMINATES, prove("FreshCyclic", "walkChain"));
    }
}
