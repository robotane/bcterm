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
 * Regression test for the integer-disequality guard split (see
 * {@link fr.univreunion.bcterm.examples.SignSplitLoop}). A {@code while (x != t)}
 * loop whose body walks {@code x} toward {@code t} terminates only because the
 * {@code !=} guard pins the exit value. The split emits the guard's two convex
 * sign-halves as separate transitions; without it the disequality is dropped, the
 * abstract ITS is spuriously non-terminating, and these methods regress to UNKNOWN.
 */
public class SignSplitLoopTest {

    private static final String CLASS =
            "target/classes/fr/univreunion/bcterm/examples/SignSplitLoop.class";

    private static TerminationResult prove(Program p, String method) throws Exception {
        ItsExporter.Result its = ItsExporter.export(p);
        File koat = File.createTempFile("bcterm-signsplit-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, its.entryByMethod.get(method)).getBytes(StandardCharsets.UTF_8));
        return new RatiProver().prove(koat);
    }

    /** Compare-to-zero ({@code ifne}): {@code |x|} sign-split loop. */
    @Test(timeout = 120000)
    public void signSplitTerminates() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        File f = new File(CLASS);
        assumeTrue("SignSplitLoop.class must exist (run mvn compile first)", f.exists());
        assertEquals("a |x|-decreasing sign-split loop terminates once the != guard is split",
                TerminationResult.TERMINATES, prove(ClassFileImporter.fromFile(f), "signSplit"));
    }

    /** Two-operand compare ({@code if_icmpne}): converge to a target from either side. */
    @Test(timeout = 120000)
    public void convergeTerminates() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        File f = new File(CLASS);
        assumeTrue("SignSplitLoop.class must exist (run mvn compile first)", f.exists());
        assertEquals("a converge-to-target loop terminates once the if_icmpne guard is split",
                TerminationResult.TERMINATES, prove(ClassFileImporter.fromFile(f), "converge"));
    }
}
