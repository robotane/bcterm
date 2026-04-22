package fr.univreunion.bcterm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
 * Backend cross-validation ({@link Main} {@code --cross-check}): classifies where each
 * TERMINATES verdict's support rests across the affine CLP(PL) backend, the in-house
 * provers and the domain guard.
 *
 * <p>The pure decision {@link CrossCheck#classifyTrust} is asserted directly (no backends);
 * the integration half exercises the divergent witness
 * {@code IntLoop.main_div_neg_diverges} ({@code while (i == -1) i = i/2 - 1}, which a
 * sound analysis must leave UNKNOWN): the affine backend reports it terminating but the
 * domain guard flags the negative recursion, so it is classified
 * {@link CrossCheck.Trust#AFFINE_DECLINED} — the affine verdict is named and kept out of the
 * portfolio rather than taken.
 */
public class CrossCheckAuditTest {

    @Test
    public void pureClassificationCoversEveryTrustBucket() {
        // soundYes dominates regardless of affine / guard.
        assertEquals(CrossCheck.Trust.SOUND_BACKED, CrossCheck.classifyTrust(true, true, true));
        assertEquals(CrossCheck.Trust.SOUND_BACKED, CrossCheck.classifyTrust(true, false, false));
        // affine-only + within domain = worth confirming separately.
        assertEquals(CrossCheck.Trust.AFFINE_ONLY, CrossCheck.classifyTrust(false, true, false));
        // affine-only + guard flags it = not taken by the portfolio.
        assertEquals(CrossCheck.Trust.AFFINE_DECLINED, CrossCheck.classifyTrust(false, true, true));
        // nobody proves it.
        assertEquals(CrossCheck.Trust.UNKNOWN, CrossCheck.classifyTrust(false, false, false));
        assertEquals(CrossCheck.Trust.UNKNOWN, CrossCheck.classifyTrust(false, false, true));
    }

    /**
     * Locks the disagreement decision (CrossCheck#isDisagreement), in particular the
     * RaTI-only branch: a YES that only RaTI/iRF reports (soundYes, affineYes=false)
     * must still be challenged by a sound non-termination witness. Before the channel
     * was broadened from {@code affineYes} to {@code affineYes || soundYes}, this case
     * — exactly the YESs most exposed to a RaTI-specific unsoundness — went unprobed.
     */
    @Test
    public void disagreementTriggersOnRatiOnlyYesNotJustAffine() {
        // The broadened case: RaTI alone says YES and a sound prover disproves the ITS.
        assertTrue("a RaTI-only YES disproved on the same ITS is a disagreement",
                CrossCheck.isDisagreement(false, true, true, false));
        assertTrue("either non-termination witness suffices (iRF -nt)",
                CrossCheck.isDisagreement(false, true, false, true));
        // The original affine-driven case still fires.
        assertTrue("affine YES disproved by RaTI is a disagreement",
                CrossCheck.isDisagreement(true, false, true, false));
        // No YES to contradict ⇒ no disagreement, even with a non-termination witness.
        assertFalse("a non-termination proof with no terminating verdict is not a disagreement",
                CrossCheck.isDisagreement(false, false, true, true));
        // A YES with no sound non-termination witness ⇒ no disagreement (agreement / unknown).
        assertFalse("a YES that no sound prover disproves is not a disagreement",
                CrossCheck.isDisagreement(true, true, false, false));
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
     * The witness: the affine backend reports the divergent loop terminating, the
     * domain guard flags its negative recursion, so the classification is
     * AFFINE_DECLINED — the affine verdict is named and kept out, not taken. (Affine
     * backend required; skipped otherwise.)
     */
    @Test
    public void divergentCeIsAffineDeclined() {
        assumeTrue("affine backend required", BinTermProver.ctiTestsEnabled());
        boolean affineYes = new BinTermProver().prove(plFile, "m_main_div_neg_diverges")
                == TerminationResult.TERMINATES;
        assertTrue("the affine backend reports this divergent loop terminating — outside its "
                + "non-negative domain, which is exactly what the guard confines", affineYes);

        boolean guardFlag = NegativeRecursionGuard.mayRecurseNegative(
                its.its, its.entryByMethod.get("main_div_neg_diverges"));
        assertTrue("the negative-pinned recursion must be flagged", guardFlag);

        // No sound prover confirms a divergent loop, so soundYes is false; with
        // affineYes && guardFlag the verdict is AFFINE_DECLINED — kept out of the portfolio.
        assertEquals("affine-only YES on a guard-flagged divergent loop must be AFFINE_DECLINED",
                CrossCheck.Trust.AFFINE_DECLINED, CrossCheck.classifyTrust(false, affineYes, guardFlag));
    }

    /**
     * The disagreement channel with teeth: {@code SlotCat2.spin} recurses on the
     * <em>same</em> node (never advances {@code n = n.next}), so it diverges whenever
     * {@code n != null} — a sound analysis must NOT prove it terminating. RaTI's
     * recurrent-set engine proves the ITS non-terminating (the firing signal iRF's
     * {@code -nt} engine never delivered), so a cross-check disagreement is raised
     * against any backend reporting it terminating. Gated on RaTI being built; the
     * affine half is asserted separately so the test still witnesses RaTI-NO firing
     * even without that backend.
     */
    @Test
    public void ratiDisprovesDivergentSpin() throws Exception {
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

        // RaTI proves the ITS non-terminating — the disagreement witness.
        boolean ratiNo = new RatiProver().provesNonTermination(koat);
        koat.delete();
        assertTrue("RaTI must prove spin's ITS non-terminating "
                + "(the teeth iRF-NO never had)", ratiNo);

        // If the affine backend is present, it reports the same default-predicate ITS
        // terminating, so affineYes && ratiNo is a genuine cross-check disagreement.
        if (BinTermProver.ctiTestsEnabled()) {
            boolean affineYes = new BinTermProver().prove(plFileFor(slot), "m_spin")
                    == TerminationResult.TERMINATES;
            assertTrue("the affine backend reports the divergent self-recursion spin "
                    + "terminating, which RaTI's non-termination proof disagrees with", affineYes);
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
