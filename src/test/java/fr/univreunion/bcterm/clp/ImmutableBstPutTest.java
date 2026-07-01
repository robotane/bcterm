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
 * Functional-BST insertion lock-tests
 * ({@link fr.univreunion.bcterm.examples.ImmutableBstPut}): the call-graph-
 * recursive descent of a persistent rebuild ranks through the CALL edges, so a
 * multi-call block (recursive dispatch + wrapper {@code <init>} in one block —
 * Kitten's {@code NonEmptyTable.put} shape) needs no composed continuation:
 * both the nested and the hoisted (Kitten-source) shapes prove at defaults.
 * The spin variant recurses on {@code this} in the same multi-call shape and
 * must never be proved terminating.
 */
public class ImmutableBstPutTest {

    private static String koatFor(String method) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/ImmutableBstPut.class");
        assumeTrue("ImmutableBstPut.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get(method);
        assumeTrue("entry for " + method + " must exist", entry != null);
        File koat = File.createTempFile("bcterm-bstput-" + method + "-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        return koat.getAbsolutePath();
    }

    @Test(timeout = 240000)
    public void functionalPutProvesAtDefaults() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertEquals("nested rebuild (recursive call + <init> in ONE block) must prove",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("main_put"))));
        assertEquals("hoisted rebuild (Kitten's NonEmptyTable.put source shape) must prove",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("main_put_split"))));
    }

    @Test(timeout = 120000)
    public void spinOnReceiverMustNotProve() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertNotEquals("recursing on THIS in the multi-call block diverges — must stay unproved",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("main_put_spin"))));
    }
}
