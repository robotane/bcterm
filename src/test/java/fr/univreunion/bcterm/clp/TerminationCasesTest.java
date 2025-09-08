package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.BeforeClass;
import org.junit.Test;

import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.TerminationResult;

public class TerminationCasesTest {

    private static File plFile;
    private static String clp;

    @BeforeClass
    public static void loadAndExport() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/TerminationCases.class");
        assumeTrue("TerminationCases.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        clp = ClpPlExporter.export(p);
        plFile = File.createTempFile("bcterm-termination-cases-", ".pl");
        Files.write(plFile.toPath(), clp.getBytes(StandardCharsets.UTF_8));
    }

    /** The {@code cti:{...}} constraint block of the clause whose head starts with {@code headFunctor}. */
    private static String constraintBlockOf(String headFunctor) {
        int h = clp.indexOf(headFunctor);
        assertTrue(headFunctor + " clause must be present", h >= 0);
        int open = clp.indexOf('{', h);
        int close = clp.indexOf('}', open);
        assertTrue(headFunctor + " clause must have a constraint block", open >= 0 && close > open);
        return clp.substring(open + 1, close);
    }

    @Test
    public void acyclicEntryPointsTerminate() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        String[] methods = {
                "main_term_single",
                "main_term_chain",
                "main_term_walk_from_next",
                "main_term_skip",
                "main_term_append_fresh",
                "main_term_copy_until_null",
                "main_term_chase_aux_acyclic",
                "main_term_chase_aux_acyclic_via_alias",
                "main_term_replace_next_acyclic"
        };
        BinTermProver prover = new BinTermProver();
        for (String method : methods) {
            assertEquals(method, TerminationResult.TERMINATES,
                    prover.prove(plFile, "m_" + method));
        }
    }

    @Test
    public void acyclicPrecisionGapsRemainUnknown() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        String[] methods = {
                "main_term_chase_aux_from_next",
                "main_term_chase_aux_shared_tail",
                // Acyclic in reality, but appendFresh's putfield-in-loop makes the
                // cyclicity analysis conservatively flag the receiver as possibly
                // cyclic, so the following walk is proved in the cyclic context.
                // Sound (UNKNOWN for a terminating program), a documented gap.
                "main_term_append_then_walk"
        };
        BinTermProver prover = new BinTermProver();
        for (String method : methods) {
            assertEquals(method, TerminationResult.UNKNOWN,
                    prover.prove(plFile, "m_" + method));
        }
    }
    @Test
    public void cyclicEntryPointsRemainUnknown() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        String[] methods = {
                "main_unknown_self_cycle",
                "main_unknown_two_cycle",
                "main_unknown_cycle_behind_next",
                "main_unknown_aux_cycle",
                "main_unknown_copy_with_cyclic_source",
                "main_unknown_alias_aux_cycle",
                "main_unknown_aux_to_two_cycle",
                "main_unknown_replace_next_cycle_via_alias"
        };
        BinTermProver prover = new BinTermProver();
        for (String method : methods) {
            assertEquals(method, TerminationResult.UNKNOWN,
                    prover.prove(plFile, "m_" + method));
        }
    }

    // -----------------------------------------------------------------------
    // Robustness sweep — additional shape/method combinations that stress the
    // polyhedral builder's loop handling (putfield growth inside a loop,
    // non-self cycles, two-phase build-then-traverse).
    // -----------------------------------------------------------------------

    @Test
    public void robustnessAcyclicTerminate() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        String[] methods = {
                "main_term_copy_single",
                "main_term_skip_long"
        };
        BinTermProver prover = new BinTermProver();
        for (String method : methods) {
            assertEquals(method, TerminationResult.TERMINATES,
                    prover.prove(plFile, "m_" + method));
        }
    }

    // -----------------------------------------------------------------------
    // Structural guard (no cTI) — regression test for the loop putfield-growth
    // fix. In copyUntilNull's loop body the cursor getfield must be non-strict
    // in the cyclic context and strict in the acyclic one, and the loop's
    // post-call tail (_ft) must NOT carry a free-value growth bound (a free SI
    // variable there derails cTI's ranking; see PolyClpRelationBuilder).
    // -----------------------------------------------------------------------

    @Test
    public void structural_copyUntilNull_loopCursorDecrease() {
        // cyclic context [1]: non-strict cursor (LI2 - LO2 >= 0), no strict form.
        String cyclic = constraintBlockOf("b_copyUntilNull_4__nc_l1__sj_0_1_ft(");
        assertTrue("cyclic copyUntilNull keeps a non-strict cursor bound",
                cyclic.contains("LI2 - LO2 >= 0"));
        assertFalse("cyclic copyUntilNull must NOT have a strict cursor decrease",
                cyclic.contains("LI2 - LO2 - 1 >= 0"));
        // acyclic context [0, 1]: strict cursor decrease (LI2 - LO2 - 1 >= 0).
        String acyclic = constraintBlockOf("b_copyUntilNull_4__nc_l0_l1__sj_0_1_ft(");
        assertTrue("acyclic copyUntilNull has a strict cursor decrease",
                acyclic.contains("LI2 - LO2 - 1 >= 0"));
    }

    @Test
    public void structural_copyUntilNull_noFreeValueGrowthInLoop() {
        // The loop _ft tail's growth bound over the freshly-built node (a free
        // post-call value) must be suppressed: its constraint block references
        // only locals/outputs, never an input-stack SI value.
        assertFalse("cyclic copyUntilNull loop tail must drop the free-value growth bound",
                constraintBlockOf("b_copyUntilNull_4__nc_l1__sj_0_1_ft(").contains("SI"));
        assertFalse("acyclic copyUntilNull loop tail must drop the free-value growth bound",
                constraintBlockOf("b_copyUntilNull_4__nc_l0_l1__sj_0_1_ft(").contains("SI"));
    }

    @Test
    public void robustnessCyclicRemainUnknown() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        // Soundness backbone: every genuinely non-terminating (cyclic) entry
        // point must stay UNKNOWN — never wrongly TERMINATES.
        String[] methods = {
                "main_unknown_copy_two_cycle_source",
                "main_unknown_skip_self_cycle",
                "main_unknown_append_to_cycle"
        };
        BinTermProver prover = new BinTermProver();
        for (String method : methods) {
            assertEquals(method, TerminationResult.UNKNOWN,
                    prover.prove(plFile, "m_" + method));
        }
    }

}
