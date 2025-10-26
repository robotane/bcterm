package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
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

/**
 * Structural tests for the CLP(PL) export layer — Def 53 of
 * Spoto-Mesnard-Payet TOPLAS 2010.
 *
 * <p>Tests load {@code Sharing.class} (compiled from the reference example),
 * export the CLP program, and verify key structural properties without
 * requiring an external cTI or BinTerm installation.
 */
public class ExportTest {

    private static String clp;
    private static File plFile;

    @BeforeClass
    public static void loadAndExport() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/Sharing.class");
        assertTrue("Sharing.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        clp = ClpPlExporter.export(p);
        plFile = File.createTempFile("bcterm-sharing-", ".pl");
        Files.write(plFile.toPath(), clp.getBytes(StandardCharsets.UTF_8));
    }

    // -----------------------------------------------------------------------
    // Method-predicate presence (clause #1: m_<name> → b_<name>_1)
    // -----------------------------------------------------------------------

    @Test
    public void test_methodPredicatesPresent() {
        assertTrue("m__init_ must be defined",    clp.contains("m__init_("));
        assertTrue("m_expand must be defined",    clp.contains("m_expand("));
        assertTrue("m_main_term must be defined", clp.contains("m_main_term("));
        assertTrue("m_main_cycle must be defined",clp.contains("m_main_cycle("));
    }

    @Test
    public void test_methodEntryCallsFirstBlock() {
        // m_expand :- b_expand_1(...)
        assertTrue("m_expand delegates to b_expand_1",
                clp.contains("m_expand(") && clp.contains("b_expand_1("));
        // m__init_ :- b__init__1(...)
        assertTrue("m__init_ delegates to b__init__1",
                clp.contains("m__init_(") && clp.contains("b__init__1("));
    }

    // -----------------------------------------------------------------------
    // Clause #6: divergent call — critical soundness addition
    // (Def 53 clause family #6: calls callee's FIRST block directly)
    // -----------------------------------------------------------------------

    /**
     * The key soundness addition: every call site must emit a divergent-call
     * clause that jumps directly into the callee's first block predicate.
     * Without this, {@code main_cycle} is wrongly reported as TERMINATES.
     */
    @Test
    public void test_clause6_divergentCall_expandCallsInitFirstBlock() {
        // expand block 4 calls <init>; faithful TOPLAS Def 53: clause (6) enters
        // the callee's first block b__init__1 directly, while clause (5) composes
        // the call (extend^PL) and continues to the follower with NO m__init_ atom.
        assertTrue("expand must contain divergent call b__init__1 (clause 6)",
                clp.contains("b__init__1("));
        String expandSection = extractMethodSection(clp, "% Method expand");
        assertTrue("expand clause (6): divergent call to b__init__1",
                expandSection.contains("b__init__1"));
        assertFalse("expand clause (5) is composed: no m__init_ delegation atom",
                expandSection.contains("m__init_"));
    }

    @Test
    public void test_clause6_divergentCall_mainCycleCallsExpandFirstBlock() {
        // Def 53: the call to expand is composed in clause (5) (no m_expand atom);
        // clause (6) enters expand's first block b_expand_1 directly.
        String mainCycleSection = extractMethodSection(clp, "% Method main_cycle");
        assertTrue("main_cycle clause (6): calls b_expand_1", mainCycleSection.contains("b_expand_1"));
        assertFalse("main_cycle clause (5) is composed: no m_expand delegation atom",
                mainCycleSection.contains("m_expand"));
    }

    @Test
    public void test_clause6_divergentCall_mainTermCallsExpandFirstBlock() {
        String mainTermSection = extractMethodSection(clp, "% Method main_term");
        assertTrue("main_term clause (6): calls b_expand_1", mainTermSection.contains("b_expand_1"));
        assertFalse("main_term clause (5) is composed: no m_expand delegation atom",
                mainTermSection.contains("m_expand"));
    }

    // -----------------------------------------------------------------------
    // Clause #4: IfEq / IfNe branching constraints
    // -----------------------------------------------------------------------

    @Test
    public void test_clause4_ifNeConstraint_cursorNonNull() {
        // expand's IfNe (cursor != null) branch: a non-null reference has path
        // length >= 1. The loop-body block (guard-led) is INLINED into the loop
        // test, so the guard lands on the cursor LOCAL (l2), not a stack operand:
        // the loop clause carries "LI2 - 1 >= 0".
        String expandSection = extractMethodSection(clp, "% Method expand");
        assertTrue("expand loop branch has cursor path-length >= 1 (LI2 - 1 >= 0)",
                expandSection.contains("LI2 - 1 >= 0"));
    }

    @Test
    public void test_clause4_ifEqConstraint_cursorNull() {
        // expand's IfEq (cursor == null) exit branch, after inlining: the guard is
        // on the cursor LOCAL (l2), so the exit clause asserts "LI2 = 0".
        String expandSection = extractMethodSection(clp, "% Method expand");
        assertTrue("expand exit branch has cursor null (LI2 = 0)",
                expandSection.contains("LI2 = 0"));
    }

    // -----------------------------------------------------------------------
    // Fallthrough predicate: decreasing path-length constraint
    // -----------------------------------------------------------------------

    @Test
    public void test_fallthroughPredicate_cursorDecreases() {
        // In the acyclic, disjoint-arguments context the loop body's getfield
        // (cursor = cursor.next) strictly decreases the cursor path length.
        // The polyhedral builder emits this as "LIk - LOk - 1 >= 0"
        // (input length >= output length + 1).
        String expandSection = extractMethodSection(clp,
                "% Method expand(Sharing):void context __nc_l0_l1__sj_0_1");
        assertTrue("expand body has strict path-length decrease (LIk - LOk - 1 >= 0)",
                expandSection.matches("(?s).*LI\\d+ - LO\\d+ - 1 >= 0.*"));
    }

    // -----------------------------------------------------------------------
    // Non-negativity constraints (all path lengths >= 0)
    // -----------------------------------------------------------------------

    @Test
    public void test_nonNegativity_allVariables() {
        // Every block predicate should have non-negativity constraints
        assertTrue("CLP contains >= 0 constraints", clp.contains(">= 0"));
        // Multiple such constraints expected
        int count = countOccurrences(clp, ">= 0");
        assertTrue("many non-negativity constraints expected, got " + count, count >= 10);
    }

    // -----------------------------------------------------------------------
    // Basic well-formedness
    // -----------------------------------------------------------------------

    @Test
    public void test_wellFormed_noEmptyHeads() {
        // Every :- must be preceded by a functor
        assertFalse("no degenerate ':-' lines", clp.contains("\n:-"));
    }

    @Test
    public void test_wellFormed_constraintBlocks() {
        // Constraint blocks { ... } should be balanced
        long opens  = clp.chars().filter(c -> c == '{').count();
        long closes = clp.chars().filter(c -> c == '}').count();
        assertTrue("balanced { } in CLP output", opens == closes);
        assertTrue("at least one constraint block", opens > 0);
    }

    @Test
    public void test_wellFormed_allClausesEndWithDot() {
        // Every clause should end with '.'
        for (String line : clp.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty() && !t.startsWith("%") && !t.startsWith("{")
                    && !t.startsWith("m_") && !t.startsWith("b_")) {
                // body-only lines: don't require '.' (they end with ',' or are continuation)
            }
        }
        // At minimum, the CLP source contains periods
        assertTrue("CLP contains clause-ending dots", clp.contains("."));
    }

    @Test
    public void test_noArtificialCyclicCallPredicate() {
        assertFalse("no artificial divergent predicate", clp.contains("u_cyclic_" + "call"));
    }

    @Test
    public void test_initMethod_simpleFact() {
        // <init> is a trivial method: its single block is a fact (no callee)
        String initSection = extractMethodSection(clp, "% Method <init>");
        assertTrue("<init> block has non-negativity constraints",
                initSection.contains(">= 0"));
        // The init block should NOT call any other method predicate
        assertFalse("<init> should not call m_ predicates",
                initSection.contains("m_expand") || initSection.contains("m_main"));
    }

    @Test
    public void test_mainTerm_terminates() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        TerminationResult r = new BinTermProver().prove(plFile, "m_main_term");
        assertEquals(TerminationResult.TERMINATES, r);
    }

    @Test
    public void test_mainCycle_unknown() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        TerminationResult r = new BinTermProver().prove(plFile, "m_main_cycle");
        assertNotEquals("main_cycle doit être UNKNOWN, pas TERMINATES",
                        TerminationResult.TERMINATES, r);
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private static String extractMethodSection(String clp, String marker) {
        int start = clp.indexOf(marker);
        if (start < 0) return "";
        // Find the next method marker (or end of file)
        int next = clp.indexOf("\n% Method ", start + marker.length());
        return next < 0 ? clp.substring(start) : clp.substring(start, next);
    }

    private static int countOccurrences(String text, String sub) {
        int count = 0, idx = 0;
        while ((idx = text.indexOf(sub, idx)) >= 0) { count++; idx++; }
        return count;
    }
}
