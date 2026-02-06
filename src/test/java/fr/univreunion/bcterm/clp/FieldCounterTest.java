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
 * Regression test for the integer-field-counter abstraction (see
 * {@link fr.univreunion.bcterm.examples.FieldCounter} and
 * {@link FieldGhostPromotion}). A loop whose counter is an instance field
 * {@code i} ({@code while (i < n) i++}) is unrankable while the field is a free
 * integer; promoting it to a ghost local makes the loop rank by {@code n - i}.
 *
 * <p>The {@link #aliasedCancelStaysUnknown} barrier pins the soundness gate: when
 * the field is also written through a second, possibly-aliasing reference
 * ({@code x.i--}), the loop can diverge (costa09-example_5) and must stay UNKNOWN —
 * the promotion must refuse to track the field.
 */
public class FieldCounterTest {

    private static final String CLASS =
            "target/classes/fr/univreunion/bcterm/examples/FieldCounter.class";

    private static TerminationResult prove(String method) throws Exception {
        Program p = ClassFileImporter.fromFile(new File(CLASS));
        ItsExporter.Result its = ItsExporter.export(p);
        File koat = File.createTempFile("bcterm-fieldcounter-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, its.entryByMethod.get(method)).getBytes(StandardCharsets.UTF_8));
        return new RatiProver().prove(koat);
    }

    /** {@code while (i < n) i++} on a field — terminates once the field is a ghost local. */
    @Test(timeout = 120000)
    public void incToNTerminates() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assumeTrue("FieldCounter.class must exist", new File(CLASS).exists());
        assertEquals("field up-counter while (i<n) i++ terminates once i is tracked",
                TerminationResult.TERMINATES, prove("incToN"));
    }

    /** {@code while (i > 0) i--} on a field — terminates (ranks by the field value). */
    @Test(timeout = 120000)
    public void decToZeroTerminates() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assumeTrue("FieldCounter.class must exist", new File(CLASS).exists());
        assertEquals("field down-counter while (i>0) i-- terminates once i is tracked",
                TerminationResult.TERMINATES, prove("decToZero"));
    }

    /**
     * Soundness barrier: the field is also decremented through a second reference
     * {@code x} that may alias {@code this} ({@code while (i<n){ i++; x.i--; }}). If
     * {@code x == this} the loop diverges, so the alias gate must refuse to promote
     * the field and the verdict must stay UNKNOWN (not falsely TERMINATES).
     */
    @Test(timeout = 120000)
    public void aliasedCancelStaysUnknown() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assumeTrue("FieldCounter.class must exist", new File(CLASS).exists());
        assertNotEquals("a field written through a possibly-aliasing reference must NOT be proved terminating",
                TerminationResult.TERMINATES, prove("aliasedCancel"));
    }
}
