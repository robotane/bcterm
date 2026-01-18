package fr.univreunion.bcterm.analysis.sharing;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.util.Collections;

import org.junit.Assume;
import org.junit.Test;

import fr.univreunion.bcterm.analysis.FixpointDivergenceException;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Soundness audit residual: the bounded-lattice fixpoints stopped at a fixed
 * iteration cap ({@code guard < 32}) WITHOUT checking convergence. If a method needs more
 * rounds, the loop returned a truncated under-approximation (a missed may-share pair →
 * false disjointness → false acyclicity → false TERMINATES). The cap is now size-aware and,
 * on non-convergence, the analysis marks the method unmodelled and aborts (→ UNKNOWN), so no
 * verdict ever rests on a non-fixpoint. This test drives the sharing fixpoint with an
 * injected cap to exercise both sides of the guard.
 *
 * <p>Fixture: {@code LinkedList.size} traverses a list — its CFG has a back-edge, so the
 * fixpoint needs more than one chaotic-iteration round.
 */
public class SharingFixpointGuardTest {

    private static final String LINKED_LIST =
            "target/classes/fr/univreunion/bcterm/examples/LinkedList.class";

    @Test
    public void nonConvergenceMarksMethodUnsupportedAndAborts() throws Exception {
        Method m = loadLoopMethod();
        int n = m.isStatic() ? 0 : 1;
        try {
            // cap = 1 cannot reach the fixpoint of a method with a back-edge.
            BytecodeSharingAnalysis.analyze(m, n, Collections.<Long>emptySet(), 1);
            fail("expected FixpointDivergenceException when the cap is exhausted before convergence");
        } catch (FixpointDivergenceException expected) {
            // sound response: refuse the truncated result.
        }
        assertTrue("a diverged analysis must mark the method unmodelled (→ UNKNOWN)",
                m.isUnsupported());
    }

    @Test
    public void convergesWithinTheNormalCap() throws Exception {
        Method m = loadLoopMethod();
        int n = m.isStatic() ? 0 : 1;
        BytecodeSharingAnalysis.Result r =
                BytecodeSharingAnalysis.analyze(m, n, Collections.<Long>emptySet());
        assertNotNull("the fixpoint must converge within the normal size-aware cap", r);
        assertFalse("a converged analysis must NOT mark the method unsupported",
                m.isUnsupported());
    }

    private static Method loadLoopMethod() throws Exception {
        File f = new File(LINKED_LIST);
        Assume.assumeTrue("LinkedList.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        Method m = p.getMethods().get("size");
        Assume.assumeTrue("LinkedList.size must load", m != null && !m.isUnsupported());
        return m;
    }
}
