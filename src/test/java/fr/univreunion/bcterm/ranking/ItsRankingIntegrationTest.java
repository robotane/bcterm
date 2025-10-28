package fr.univreunion.bcterm.ranking;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * End-to-end checks of the in-house Farkas/ADFG ranking on the real path-length
 * ITS exported from compiled examples. Locks in two things:
 * <ul>
 *   <li>a genuine <em>win</em> over cTI — the constant-bound up-counter
 *       {@code NumericLoops.boundedUp}, which cTI cannot rank;</li>
 *   <li><em>soundness</em> on the recursive {@code ListEx.reverse}, whose
 *       divergent recursion edge carries no decreasing argument: no ranking can
 *       (or may) prove it on this model — it must stay UNKNOWN (a regression
 *       guard for the SCC-detection correctness).</li>
 * </ul>
 */
public class ItsRankingIntegrationTest {

    private static FarkasRanking.Verdict prove(String example, String method) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/" + example + ".class");
        assumeTrue(example + ".class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = null;
        for (Method m : p.getMethods().values())
            if (m.getName().equals(method)) { entry = its.entryByMethod.get(m.presentationName()); break; }
        return FarkasRanking.prove(its.its, entry);
    }

    @Test
    public void boundedUp_constantBoundUpCounter_rankedWhereCtiCannot() throws Exception {
        // for (i = 0; i < 1000; i++) — cTI cannot rank an increasing counter against
        // a constant bound; the Farkas synthesis ranks it with 1000 - i.
        assertEquals(FarkasRanking.Verdict.TERMINATES, prove("NumericLoops", "boundedUp"));
    }

    @Test
    public void reverse_recursiveWithoutDecreasingDivergentArg_staysUnknown() throws Exception {
        // The divergent recursion edge b_reverse_4 -> b_reverse_1 carries no
        // decreasing argument, so the recursive SCC is genuinely unrankable on this
        // model (iRankFinder agrees). Must be UNKNOWN — never a false TERMINATES.
        assertEquals(FarkasRanking.Verdict.UNKNOWN, prove("ListEx", "reverse"));
    }

    @Test
    public void intCounterDownLoop_ranked() throws Exception {
        // Plain decreasing counter — must be ranked (sanity that real single-block loops work).
        assertEquals(FarkasRanking.Verdict.TERMINATES, prove("IntLoop", "main_count_down"));
    }
}
