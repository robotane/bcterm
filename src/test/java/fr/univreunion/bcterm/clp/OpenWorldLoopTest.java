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
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Audit A1 / S1 — a call to an in-program callee BCTerm could not analyse
 * (unsupported) must diverge, not act as a terminating sink. {@code caller} is a
 * bounded loop calling {@code helper}: with {@code helper} analysable it
 * TERMINATES; once {@code helper} is marked {@code unsupported} the call routes to
 * the non-terminating sink and {@code caller} must become UNKNOWN (sound — a
 * diverging helper is not ruled out).
 */
public class OpenWorldLoopTest {

    private static final String CLASS =
            "target/classes/fr/univreunion/bcterm/examples/OpenWorldLoop.class";

    private static TerminationResult proveCaller(Program p) throws Exception {
        ItsExporter.Result its = ItsExporter.export(p);
        File koat = File.createTempFile("bcterm-openworld-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, its.entryByMethod.get("caller")).getBytes(StandardCharsets.UTF_8));
        return new RatiProver().prove(koat);
    }

    @Test(timeout = 120000)
    public void analysableHelperKeepsCallerTerminating() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        File f = new File(CLASS);
        assumeTrue("OpenWorldLoop.class must exist", f.exists());
        assertEquals("a bounded loop calling an analysable (terminating) helper terminates",
                TerminationResult.TERMINATES, proveCaller(ClassFileImporter.fromFile(f)));
    }

    @Test(timeout = 120000)
    public void unanalysableHelperMakesCallerUnknown() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        File f = new File(CLASS);
        assumeTrue("OpenWorldLoop.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        for (Method m : p.getMethods().values()) {
            if (m.getName().equals("helper")) m.markUnsupported("test: simulated unanalysable callee");
        }
        assertNotEquals("a call to an unanalysable in-program callee must keep the caller UNKNOWN",
                TerminationResult.TERMINATES, proveCaller(p));
    }
}
