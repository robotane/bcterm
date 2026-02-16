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
 * Regression test for the field-counter-through-accessor-call abstraction (see
 * {@link fr.univreunion.bcterm.examples.AccessorFieldCounter} and
 * {@link AccessorFieldGhostPromotion}, the call-bearing companion of
 * {@link FieldGhostPromotion}). A loop whose counter is an instance field read and
 * written only through {@code getF()}/{@code setF(x)} calls is unrankable while the
 * field hides behind the callees; promoting it to a ghost local makes the loop rank.
 *
 * <p>The two barriers pin the soundness gate: {@link #aliasedCancelStaysUnknown}
 * (two writers, possibly aliasing) and {@link #differentPathGuardStaysUnknown}
 * (guard and decrement on different paths) both can diverge and must stay UNKNOWN.
 */
public class AccessorFieldCounterTest {

    private static final String CLASS =
            "target/classes/fr/univreunion/bcterm/examples/AccessorFieldCounter.class";

    private static TerminationResult prove(String method) throws Exception {
        Program p = ClassFileImporter.fromFile(new File(CLASS));
        ItsExporter.Result its = ItsExporter.export(p);
        File koat = File.createTempFile("bcterm-accessorcounter-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, its.entryByMethod.get(method)).getBytes(StandardCharsets.UTF_8));
        return new RatiProver().prove(koat);
    }

    /** Counter through accessor calls on a stable path — terminates once tracked. */
    @Test(timeout = 120000)
    public void countDownTerminates() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assumeTrue("AccessorFieldCounter.class must exist", new File(CLASS).exists());
        assertEquals("while (c.getF()>0) c.setF(c.getF()-1) terminates once c.f is a ghost",
                TerminationResult.TERMINATES, prove("countDown"));
    }

    /**
     * Soundness barrier: the field is written through two possibly-aliasing
     * references (the decrement on {@code c} and an increment on {@code x}). If
     * {@code x == c} the loop diverges, so the single-writer gate must refuse to
     * promote and the verdict must stay UNKNOWN.
     */
    @Test(timeout = 120000)
    public void aliasedCancelStaysUnknown() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assumeTrue("AccessorFieldCounter.class must exist", new File(CLASS).exists());
        assertNotEquals("a counter field written through a second possibly-aliasing setter must NOT be proved terminating",
                TerminationResult.TERMINATES, prove("aliasedCancel"));
    }

    /**
     * Soundness barrier: the loop is guarded by {@code c.getF()} but decrements
     * {@code d.getF()}. If {@code c != d} the guard never changes and the loop
     * diverges, so the receiver-path match must leave the guard read free and the
     * verdict must stay UNKNOWN.
     */
    @Test(timeout = 120000)
    public void differentPathGuardStaysUnknown() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assumeTrue("AccessorFieldCounter.class must exist", new File(CLASS).exists());
        assertNotEquals("a counter whose guard and decrement act on different paths must NOT be proved terminating",
                TerminationResult.TERMINATES, prove("differentPathGuard"));
    }
}
