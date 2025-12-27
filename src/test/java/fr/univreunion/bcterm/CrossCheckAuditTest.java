package fr.univreunion.bcterm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.PrintWriter;

import org.junit.BeforeClass;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import fr.univreunion.bcterm.clp.ClpPlExporter;
import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.NegativeRecursionGuard;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * The soundness cross-check audit ({@link Main} {@code --cross-check}, roadmap D.1):
 * a systematic trust-boundary classification confronting the UNSOUND paper backend
 * (cTI) with the negative-recursion guard, classifying where each TERMINATES verdict's
 * trust actually rests.
 *
 * <p>The pure decision {@link Main#classifyTrust} is asserted directly (no backends);
 * the integration half exercises the documented CE 4.1 witness
 * {@code IntLoop.main_div_neg_diverges}: cTI <em>unsoundly</em> proves the divergent
 * {@code while (i == -1) i = i/2 - 1} terminating, the guard flags its negative
 * recursion, so the audit must bucket it {@link Main.Trust#CTI_DECLINED} — the safe
 * outcome the portfolio relies on, and proof the audit names the risk rather than
 * trusting it.
 */
public class CrossCheckAuditTest {

    @Test
    public void pureClassificationCoversEveryTrustBucket() {
        // soundYes dominates regardless of cTI / guard.
        assertEquals(Main.Trust.SOUND_BACKED, Main.classifyTrust(true, true, true));
        assertEquals(Main.Trust.SOUND_BACKED, Main.classifyTrust(true, false, false));
        // cTI-only + guard clear = the residual risk surface.
        assertEquals(Main.Trust.CTI_ONLY_TRUSTED, Main.classifyTrust(false, true, false));
        // cTI-only + guard flags it = declined by the portfolio (safe).
        assertEquals(Main.Trust.CTI_DECLINED, Main.classifyTrust(false, true, true));
        // nobody proves it.
        assertEquals(Main.Trust.UNKNOWN, Main.classifyTrust(false, false, false));
        assertEquals(Main.Trust.UNKNOWN, Main.classifyTrust(false, false, true));
    }

    // --- Integration on the CE 4.1 witness -----------------------------------

    private static Program program;
    private static ItsExporter.Result its;
    private static File plFile;

    @BeforeClass
    public static void export() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist (run mvn compile first)", f.exists());
        program = ClassFileImporter.fromFile(f);
        its = ItsExporter.export(program);
        plFile = File.createTempFile("bcterm-xck-", ".pl");
        try (PrintWriter pw = new PrintWriter(plFile)) {
            pw.print(ClpPlExporter.export(program));
        }
    }

    /**
     * The witness: cTI unsoundly proves the divergent loop terminating, the guard
     * flags it, so the audit classifies it CTI_DECLINED — cTI's proof is named and
     * refused, not trusted. (cTI required; skipped otherwise.)
     */
    @Test
    public void divergentCeIsClassifiedCtiDeclined() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        boolean ctiYes = new BinTermProver().prove(plFile, "m_main_div_neg_diverges")
                == TerminationResult.TERMINATES;
        assertTrue("cTI is unsound here — it must (wrongly) prove the divergent loop terminating, "
                + "which is exactly what the guard + audit exist to catch", ctiYes);

        boolean guardFlag = NegativeRecursionGuard.mayRecurseNegative(
                its.its, its.entryByMethod.get("main_div_neg_diverges"));
        assertTrue("the negative-pinned recursion must be flagged", guardFlag);

        // No sound prover confirms a divergent loop, so soundYes is false; with
        // ctiYes && guardFlag the audit declines cTI's proof — the safe bucket.
        assertEquals("cTI-only YES on a guard-flagged divergent loop must be DECLINED, not trusted",
                Main.Trust.CTI_DECLINED, Main.classifyTrust(false, ctiYes, guardFlag));
    }

    /**
     * The contradiction channel with teeth: {@code SlotCat2.spin} recurses on the
     * <em>same</em> node (never advances {@code n = n.next}), so it diverges whenever
     * {@code n != null} — a sound analysis must NOT prove it terminating. cTI
     * <em>unsoundly</em> does; RaTI's recurrent-set engine proves the very same ITS
     * non-terminating. The cross-check must therefore raise a CONTRADICTION (this is
     * the firing signal iRF's {@code -nt} engine never delivered). Gated on RaTI being
     * built; cTI half asserted separately so the test still witnesses RaTI-NO firing
     * even without cTI.
     */
    @Test
    public void ratiRefutesCtiOnDivergentSpin() throws Exception {
        assumeTrue("RaTI jar required (mvn -f solvers/rati package)", RatiProver.isAvailable());

        File f = new File("target/classes/fr/univreunion/bcterm/examples/SlotCat2.class");
        assumeTrue("SlotCat2.class must exist (run mvn compile first)", f.exists());
        Program slot = ClassFileImporter.fromFile(f);
        ItsExporter.Result slotIts = ItsExporter.export(slot);

        String entry = slotIts.entryByMethod.get("spin");
        assertTrue("spin must have an ITS entry", entry != null);
        File koat = File.createTempFile("bcterm-spin-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(slotIts.its, entry).getBytes(StandardCharsets.UTF_8));

        // RaTI proves the ITS non-terminating — the contradiction witness.
        boolean ratiNo = new RatiProver().provesNonTermination(koat);
        koat.delete();
        assertTrue("RaTI must refute cTI by proving spin's ITS non-terminating "
                + "(the teeth iRF-NO never had)", ratiNo);

        // If cTI is present, it unsoundly proves the same default-predicate ITS
        // terminating, so ctiYes && ratiNo is a genuine contradiction.
        if (BinTermProver.findCtiSrc() != null) {
            boolean ctiYes = new BinTermProver().prove(plFileFor(slot), "m_spin")
                    == TerminationResult.TERMINATES;
            assertTrue("cTI is unsound on spin — it must (wrongly) prove the divergent "
                    + "self-recursion terminating, which RaTI-NO refutes", ctiYes);
        }
    }

    private static File plFileFor(Program p) throws Exception {
        File pl = File.createTempFile("bcterm-xck-pl-", ".pl");
        try (PrintWriter pw = new PrintWriter(pl)) {
            pw.print(ClpPlExporter.export(p));
        }
        return pl;
    }
}
