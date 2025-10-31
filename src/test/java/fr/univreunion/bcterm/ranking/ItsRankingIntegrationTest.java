package fr.univreunion.bcterm.ranking;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.ItsRankingProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * End-to-end checks of the in-house Farkas/ADFG ranking on the real path-length
 * ITS exported from compiled examples. Locks in:
 * <ul>
 *   <li>a genuine <em>win</em> over cTI — the constant-bound up-counter
 *       {@code NumericLoops.boundedUp}, which cTI cannot rank;</li>
 *   <li>the <em>BinTerm</em> win — {@code ListEx.reverse} terminates for acyclic
 *       inputs (the article's whole-program result) which cTI cannot prove even
 *       conditionally; the per-SCC ranker does, on the {@code __nc} context;</li>
 *   <li><em>soundness</em>: {@code reverse} is UNKNOWN in the default
 *       (possibly-cyclic) context — its spine decrease is non-strict there, so a
 *       cyclic receiver could diverge (a regression guard for SCC detection and
 *       the divergent-edge argument binding).</li>
 * </ul>
 */
public class ItsRankingIntegrationTest {

    private static String entry(ItsExporter.Result its, Program p, String method) {
        for (Method m : p.getMethods().values())
            if (m.getName().equals(method)) return its.entryByMethod.get(m.presentationName());
        return null;
    }

    private static FarkasRanking.Verdict prove(String example, String method) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/" + example + ".class");
        assumeTrue(example + ".class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        return FarkasRanking.prove(its.its, entry(its, p, method));
    }

    @Test
    public void boundedUp_constantBoundUpCounter_rankedWhereCtiCannot() throws Exception {
        // for (i = 0; i < 1000; i++) — cTI cannot rank an increasing counter against
        // a constant bound; the Farkas synthesis ranks it with 1000 - i.
        assertEquals(FarkasRanking.Verdict.TERMINATES, prove("NumericLoops", "boundedUp"));
    }

    @Test
    public void reverse_defaultPossiblyCyclicContext_staysUnknown() throws Exception {
        // In the default (possibly-cyclic) context the spine decrease is non-strict
        // (SO0 ≤ LI0, not ≤ LI0−1), so a cyclic receiver could diverge: UNKNOWN is
        // the sound answer — never a false TERMINATES. Regression guard for SCC
        // detection and the divergent-edge argument binding.
        assertEquals(FarkasRanking.Verdict.UNKNOWN, prove("ListEx", "reverse"));
    }

    @Test
    public void reverse_acyclicContext_ranksWhereCtiCannotEvenConditionally() throws Exception {
        // The BinTerm result: reverse terminates for acyclic inputs. cTI cannot
        // prove it even conditionally (the append conditional bound on the unbounded
        // recursive output collapses its term-condition); the per-SCC ranker does,
        // on the __nc context — enabled by binding the divergent call's argument.
        File f = new File("target/classes/fr/univreunion/bcterm/examples/ListEx.class");
        assumeTrue("ListEx.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        assertEquals(TerminationResult.TERMINATES,
                new ItsRankingProver().proveAcyclic(its.its, entry(its, p, "reverse")));
    }

    @Test
    public void intCounterDownLoop_ranked() throws Exception {
        // Plain decreasing counter — must be ranked (sanity that real single-block loops work).
        assertEquals(FarkasRanking.Verdict.TERMINATES, prove("IntLoop", "main_count_down"));
    }
}
