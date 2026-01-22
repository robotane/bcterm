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
 * Acyclicity of a loop-built, method-returned list. A
 * {@code new} inside a loop is one allocation site, so the interprocedural cyclicity
 * summary's self-cycle test ({@code recv ∩ value ∩ allocId}) fired on the acyclic
 * prepend {@code x.next = head} (distinct fresh nodes, same site), tagging the returned
 * list SELF_CYCLIC — a caller then could not rank a traversal over it. The fix gates the
 * tag on sharing: a real self-cycle needs value to may-share recv, which the fresh-node
 * prepend does not. This is the precision dual of the U3 soundness tag.
 *
 * <p>Fixture {@link fr.univreunion.bcterm.examples.ListWalkProbe}: the loop-built-then-walked
 * variants must be provable; the soundness duals (a real self-cycle) are guarded by
 * {@link FreshCyclicTest} / {@link StaticCyclicTest} and must stay UNKNOWN.
 */
public class CyclicReturnTest {

    private static TerminationResult prove(String method) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/ListWalkProbe.class");
        assumeTrue("ListWalkProbe.class must exist (run mvn compile first)", f.exists());
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get(method);
        assumeTrue("entry for " + method + " must exist", entry != null);
        File koat = File.createTempFile("bcterm-cyclicret-" + method + "-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        return new RatiProver().prove(koat);
    }

    @Test(timeout = 120000)
    public void loopBuiltReturnedListIsWalkable() throws Exception {
        // Built by a helper that RETURNS the loop-built list, then walked locally.
        assertEquals("walking a loop-built list returned from a method must be provable "
                        + "(the prepend x.next = head is acyclic, not a self-cycle)",
                TerminationResult.TERMINATES, prove("walkLocal"));
    }

    @Test(timeout = 120000)
    public void loopBuiltListPassedToCalleeIsWalkable() throws Exception {
        assertEquals("a loop-built list returned then passed to a traversal callee must be provable",
                TerminationResult.TERMINATES, prove("mainParam"));
    }

    @Test(timeout = 120000)
    public void loopBuiltListStoredInFieldIsWalkable() throws Exception {
        assertEquals("a loop-built list returned then stored in a field and walked must be provable",
                TerminationResult.TERMINATES, prove("mainField"));
    }

    @Test(timeout = 120000)
    public void instanceCallOnTraversalReceiverDoesNotBlockWalk() throws Exception {
        // walkLocalRecv calls the nested Node.recv() ON the cursor each iteration.
        // recv() mutates nothing, so the cursor's path-length decrease must survive
        // the call. This requires the nested Node companion to be loaded by the
        // single-class import (else recv() is an open-world callee that havocs the
        // receiver) — the chargement-artefact fix in ClassFileImporter.fromFile.
        assertEquals("an in-program instance call on the traversal cursor whose callee "
                        + "mutates nothing must not havoc the cursor's path length",
                TerminationResult.TERMINATES, prove("walkLocalRecv"));
    }
}
