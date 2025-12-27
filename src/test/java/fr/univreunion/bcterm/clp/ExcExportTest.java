package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Exception support — Example 5 of Spoto-Mesnard-Payet TOPLAS 2010 (Figure 3,
 * {@code Exc.main}). The importer builds exceptional edges from each throwing
 * instruction in a {@code try} region to the handler block (whose entry resets
 * the operand stack to the single caught exception via {@code catch}), then a
 * null-pointer analysis prunes the edges of instructions whose receiver is
 * definitely non-null — the article's precision step that lets such loops
 * terminate.
 */
public class ExcExportTest {

    private static Program load() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/Exc.class");
        assumeTrue("Exc.class must exist (run mvn compile first)", f.exists());
        return ClassFileImporter.fromFile(f);
    }

    private static File exportToPl(Program p) throws Exception {
        File pl = File.createTempFile("bcterm-exc-", ".pl");
        Files.write(pl.toPath(), ClpPlExporter.export(p).getBytes(StandardCharsets.UTF_8));
        return pl;
    }

    /** A method with a {@code try/catch} must import and export without crashing. */
    @Test(timeout = 60000)
    public void excExportsWithoutCrashing() throws Exception {
        Program p = load();
        String clp = ClpPlExporter.export(p);
        assertTrue("export must produce the try/catch methods",
                clp.contains("m_main_exc") && clp.contains("m_main_exc_var"));
    }

    /**
     * End-to-end null-pointer pruning. {@code main_exc_var}'s {@code catch}
     * re-enters the loop without decrementing the counter — an apparent infinite
     * loop. But the {@code putfield} receiver {@code e = new Exc()} is definitely
     * non-null, so the impossible {@code catch} edge is pruned and the body is the
     * plain down-counter {@code i > 0; i--}, which TERMINATES. Without exceptional
     * edges + pruning this would be wrong (unsound) or stuck (UNKNOWN).
     */
    @Test(timeout = 60000)
    public void nonNullReceiverPrunesCatchEdgeAndTerminates() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        File pl = exportToPl(load());
        assertEquals("pruned catch edge → down-counter terminates",
                TerminationResult.TERMINATES,
                new BinTermProver().prove(pl, "m_main_exc_var"));
    }

    /**
     * Soundness guard. {@code main_exc_param}'s receiver is a <em>parameter</em>
     * (possibly null), so its {@code catch} edge must NOT be pruned: the handler
     * re-enters the loop without decrementing the counter, an apparent infinite
     * loop, so termination must stay UNKNOWN. Guards against unsound over-pruning.
     */
    @Test(timeout = 60000)
    public void possiblyNullReceiverIsNotPruned() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        File pl = exportToPl(load());
        assertNotEquals("possibly-null receiver must keep main_exc_param UNKNOWN (sound)",
                TerminationResult.TERMINATES,
                new BinTermProver().prove(pl, "m_main_exc_param"));
    }

    /**
     * Soundness guard for {@code athrow}. An explicit {@code throw} always raises,
     * so its {@code catch} edge must never be pruned (the block has no normal
     * successor). {@code main_rethrow}'s handler re-enters the loop without
     * decrementing the counter, so it must stay UNKNOWN. Without the always-throws
     * guard the edge would be pruned, the throw block would dead-end, and the loop
     * would be wrongly proved terminating.
     */
    @Test(timeout = 60000)
    public void alwaysThrowingEdgeIsNotPruned() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        File pl = exportToPl(load());
        assertNotEquals("athrow's catch edge must not be pruned (main_rethrow UNKNOWN)",
                TerminationResult.TERMINATES,
                new BinTermProver().prove(pl, "m_main_rethrow"));
    }

    /**
     * Soundness guard for audit S4 — {@code idiv} must be in {@code canThrow}. The
     * {@code catch (ArithmeticException)} handler re-enters the loop without
     * decrementing the counter; if the division's exceptional edge is built, that
     * non-decrementing path keeps {@code main_arith_catch} UNKNOWN. Were {@code idiv}
     * missing from {@code canThrow}, the handler would be pruned as unreachable and
     * the loop wrongly proved terminating.
     */
    @Test(timeout = 60000)
    public void divisionCatchEdgeIsNotPruned() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        File pl = exportToPl(load());
        assertNotEquals("idiv's catch edge must be built (main_arith_catch UNKNOWN)",
                TerminationResult.TERMINATES,
                new BinTermProver().prove(pl, "m_main_arith_catch"));
    }

    /**
     * Type-aware pruning (TOPLAS §5). {@code main_typed_catch_mismatch} is the loop
     * of {@code main_exc_param} (parameter receiver → the null analysis keeps the
     * putfield's NPE edge) but with a {@code catch (ArithmeticException)} that can
     * NEVER catch the {@code putfield}'s {@code NullPointerException}. The spurious
     * edge is pruned by type, the body collapses to the plain down-counter, and it
     * TERMINATES — whereas the type-matched {@code main_exc_param} stays UNKNOWN
     * (above). The pair is precision (this) + soundness (that): pruning fires only
     * when the catch type provably cannot catch the thrown exception.
     */
    @Test(timeout = 60000)
    public void mismatchedCatchTypeIsPrunedAndTerminates() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        File pl = exportToPl(load());
        assertEquals("catch(ArithmeticException) cannot catch the putfield NPE — "
                + "spurious edge pruned, main_typed_catch_mismatch TERMINATES",
                TerminationResult.TERMINATES,
                new BinTermProver().prove(pl, "m_main_typed_catch_mismatch"));
    }
}
