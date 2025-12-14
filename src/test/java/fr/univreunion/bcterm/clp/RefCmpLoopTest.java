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
 * Audit (opcode coverage) — {@code if_acmpeq}/{@code if_acmpne} must pop their two
 * reference operands, not fall through to the GOTO default (which desynced the
 * operand stack). {@code countWhileBounded} terminates purely on its int
 * down-counter while exercising an {@code if_acmp} in the loop body; if the
 * two-operand pop were missing the operand stack would be unbalanced and the
 * exported model malformed. The export-and-prove round-trip both exercises the
 * import (no desync / no throw) and confirms the model is still well-formed.
 */
public class RefCmpLoopTest {

    private static final String CLASS =
            "target/classes/fr/univreunion/bcterm/examples/RefCmpLoop.class";

    private static TerminationResult prove(Program p, String method) throws Exception {
        ItsExporter.Result its = ItsExporter.export(p);
        File koat = File.createTempFile("bcterm-refcmp-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, its.entryByMethod.get(method)).getBytes(StandardCharsets.UTF_8));
        return new RatiProver().prove(koat);
    }

    @Test(timeout = 120000)
    public void refCompareInBodyDoesNotDesyncStack() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        File f = new File(CLASS);
        assumeTrue("RefCmpLoop.class must exist", f.exists());
        assertEquals("a bounded down-counter with an if_acmp in the body terminates",
                TerminationResult.TERMINATES, prove(ClassFileImporter.fromFile(f), "countWhileBounded"));
    }

    @Test(timeout = 120000)
    public void refCompareAsLoopGuardImportsCleanly() throws Exception {
        File f = new File(CLASS);
        assumeTrue("RefCmpLoop.class must exist", f.exists());
        // Exporting the reference-traversal loop must not throw (a stack desync from
        // the un-popped if_acmp operands would surface as a malformed-frame failure).
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        assertEquals("walkToSentinel must have an ITS entry location",
                true, its.entryByMethod.get("walkToSentinel") != null);
    }
}
