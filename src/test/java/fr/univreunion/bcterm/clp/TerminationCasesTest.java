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
    // fix, on the faithful TOPLAS Def 53 clause (5): the call is composed
    // (extend^PL) into the SINGLE recursive loop-body clause — no _ft split — and
    // that clause must keep a context-sensitive cursor decrease (non-strict cyclic,
    // strict acyclic) and NOT carry a free-value growth bound (a free input-stack
    // SI there would admit a spurious affine ranking; see PolyClpRelationBuilder).
    // -----------------------------------------------------------------------

    /**
     * Constraint block of the COMPOSED (recursive) clause of a call-block head —
     * the second clause emitted for it, the first being the Def 53 divergent
     * clause (6) that enters the callee's first block.
     */
    private static String composedConstraintOf(String headFunctor) {
        // Match clause HEADS only (functor at the start of a line), not body-atom
        // occurrences of the same functor in another clause's body. The divergent
        // clause (6) is emitted first, the composed clause (5) second.
        String marker = "\n" + headFunctor;
        int h1 = clp.indexOf(marker);
        assertTrue(headFunctor + " divergent clause must be present", h1 >= 0);
        int h2 = clp.indexOf(marker, h1 + 1);
        assertTrue(headFunctor + " composed clause must be present", h2 >= 0);
        int open = clp.indexOf('{', h2);
        int close = clp.indexOf('}', open);
        assertTrue(headFunctor + " composed clause must have a constraint block",
                open >= 0 && close > open);
        return clp.substring(open + 1, close);
    }

    @Test
    public void structural_copyUntilNull_loopCursorDecrease() {
        // cyclic context [1]: non-strict cursor (LI2 - LO2 >= 0), no strict form.
        String cyclic = composedConstraintOf("b_copyUntilNull_4__nc_l1__sj_0_1(");
        assertTrue("cyclic copyUntilNull keeps a non-strict cursor bound",
                cyclic.contains("LI2 - LO2 >= 0"));
        assertFalse("cyclic copyUntilNull must NOT have a strict cursor decrease",
                cyclic.contains("LI2 - LO2 - 1 >= 0"));
        // acyclic context [0, 1]: strict cursor decrease (LI2 - LO2 - 1 >= 0).
        String acyclic = composedConstraintOf("b_copyUntilNull_4__nc_l0_l1__sj_0_1(");
        assertTrue("acyclic copyUntilNull has a strict cursor decrease",
                acyclic.contains("LI2 - LO2 - 1 >= 0"));
    }

    @Test
    public void structural_copyUntilNull_noFreeValueGrowthInLoop() {
        // The composed loop-body clause must not carry a free-value growth bound
        // over the freshly-built node: the only input-stack (SI) references allowed
        // are benign non-negativity bounds (SIk >= 0); no SI may feed a growth
        // inequality on the cursor output.
        for (String head : new String[]{
                "b_copyUntilNull_4__nc_l1__sj_0_1(",
                "b_copyUntilNull_4__nc_l0_l1__sj_0_1("}) {
            String body = composedConstraintOf(head).replaceAll("SI\\d+ >= 0", "");
            assertFalse(head + " composed loop clause must drop the free-value growth bound",
                    body.contains("SI"));
        }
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
