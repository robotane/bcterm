package fr.univreunion.bcterm;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.RatiProver;

/**
 * Locks the verdict-path wiring of the sound non-termination certificate: the exact
 * {@link RankingCascade#certifiesNonTerm} call {@link VerdictLoop} makes when
 * {@code -Dbcterm.nonTermRealizable} is on. Certifies a stationary EXACT infinite loop
 * and an existential-input field loop; refuses a terminating down-counter and a LOSSY
 * division guard. (The checker itself is unit-tested in {@code NonTermRealizabilityTest};
 * this guards the {@code entryByMethod} lookup + in-process handoff the emitter uses.)
 */
public class RankingCascadeNonTermTest {

    private static ItsExporter.Result its() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/NonTermShapes.class");
        assumeTrue("NonTermShapes.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        return ItsExporter.export(p);
    }

    @Test(timeout = 120000)
    public void certifiesGenuineNonTerminators() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        RatiProver rati = new RatiProver();
        ItsExporter.Result its = its();
        assertTrue("stuck (stationary EXACT loop) must be certified",
                RankingCascade.certifiesNonTerm(rati, its, "stuck"));
        assertTrue("fieldLoop (existential-input) must be certified",
                RankingCascade.certifiesNonTerm(rati, its, "fieldLoop"));
    }

    @Test(timeout = 120000)
    public void refusesTerminatingAndLossyMethods() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        RatiProver rati = new RatiProver();
        ItsExporter.Result its = its();
        assertFalse("a terminating down-counter must never be certified non-terminating",
                RankingCascade.certifiesNonTerm(rati, its, "down"));
        assertFalse("a LOSSY division guard must not be certified non-terminating",
                RankingCascade.certifiesNonTerm(rati, its, "divGuard"));
    }

    /** An unknown method name yields no entry functor → a best-effort false, never a throw. */
    @Test
    public void unknownMethodIsSafelyFalse() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertFalse(RankingCascade.certifiesNonTerm(new RatiProver(), its(), "no_such_method"));
    }
}
