package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import apron.ApronException;
import apron.Environment;
import apron.Lincons1;
import apron.Linexpr1;
import apron.MpqScalar;

import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.ItsLinearConstraint;
import fr.univreunion.bcterm.its.ItsLinearExpression;
import fr.univreunion.bcterm.its.ItsLocation;
import fr.univreunion.bcterm.its.ItsTransition;

/**
 * Validates {@link ItsConstraints} — the structured extraction of ITS linear
 * constraints from a path-length {@link PLPolyhedron} — and the {@code its}
 * data model. This is the brick the ITS builder consumes; getting the
 * coefficients/operator right here is what makes the iRankFinder/KoAT printers
 * faithful.
 */
public class ItsConstraintsTest {

    /**
     * A down-counter step {@code LO0 = LI0 - 1} must come out as a single EQ
     * constraint relating {@code LI0} and {@code LO0} with constant -1 (up to the
     * sign Apron normalises to). This is the canonical "rank is LI0" transition.
     */
    @Test
    public void downCounterStepExtractsAsEquality() throws ApronException {
        PLPolyhedron top = PLPolyhedron.top(1, 0, 1, 0);   // vars li0, lo0
        Environment env = top.getEnvironment();
        // li0 - lo0 - 1 = 0   (i.e. lo0 = li0 - 1)
        PLPolyhedron p = top.addConstraints(new Lincons1[]{
                eq(env, "li0", 1, "lo0", -1, -1)});

        List<ItsLinearConstraint> cs = ItsConstraints.extract(p, "LI", "SI", "LO", "SO");
        assertEquals("exactly one non-trivial constraint", 1, cs.size());

        ItsLinearConstraint c = cs.get(0);
        assertEquals(ItsLinearConstraint.Op.EQ, c.op());
        ItsLinearExpression e = c.lhs();
        long a = e.coefficient("LI0");
        long b = e.coefficient("LO0");
        assertTrue("LI0 appears", a != 0);
        // lo0 = li0 - 1  ⇔  a*LI0 - a*LO0 - a = 0 for some a: b = -a and const = -a.
        assertEquals("LO0 coeff is the negation of LI0 coeff", -a, b);
        assertEquals("constant encodes the -1 step", -a, e.constant());
        // No spurious stack/extra variables.
        assertEquals(2, e.variables().size());
    }

    /**
     * An inequality {@code SI0 >= 0} (path lengths are non-negative) must extract
     * as a {@code GE} constraint, and the prefixes must rename {@code si} → {@code SI}.
     */
    @Test
    public void nonNegativeStackExtractsAsGe() throws ApronException {
        PLPolyhedron top = PLPolyhedron.top(0, 1, 0, 0);   // var si0
        Environment env = top.getEnvironment();
        PLPolyhedron p = top.addConstraints(new Lincons1[]{ge(env, "si0", 1, 0)});

        List<ItsLinearConstraint> cs = ItsConstraints.extract(p, "LI", "SI", "LO", "SO");
        assertEquals(1, cs.size());
        assertEquals(ItsLinearConstraint.Op.GE, cs.get(0).op());
        assertEquals(1, cs.get(0).lhs().coefficient("SI0"));
    }

    /** The universe (top) polyhedron has no non-trivial constraints. */
    @Test
    public void topHasNoConstraints() {
        PLPolyhedron top = PLPolyhedron.top(1, 0, 1, 0);
        assertTrue(ItsConstraints.extract(top, "LI", "SI", "LO", "SO").isEmpty());
    }

    /** The data model assembles and dumps a readable transition. */
    @Test
    public void transitionToStringIsReadable() {
        ItsLocation src = new ItsLocation("b_loop_1", Arrays.asList("LI0", "LI1"));
        ItsLocation tgt = new ItsLocation("b_loop_2", Arrays.asList("LI0", "LO1"));
        ItsLinearExpression e = new ItsLinearExpression.Builder()
                .addTerm("LI1", 1).addTerm("LO1", -1).addConstant(-1).build();
        ItsTransition t = new ItsTransition(src, tgt,
                Collections.singletonList(new ItsLinearConstraint(e, ItsLinearConstraint.Op.EQ)));

        IntegerTransitionSystem its = new IntegerTransitionSystem("loop", "b_loop_1");
        its.addTransition(t);

        assertTrue(t.isSupported());
        assertFalse(its.hasUnsupportedTransition());
        assertEquals(2, its.locations().size());
        String dump = its.toString();
        assertTrue(dump.contains("b_loop_1") && dump.contains("->") && dump.contains("b_loop_2"));
    }

    /** An unsupported transition is visible to backends (forces a sound UNKNOWN). */
    @Test
    public void unsupportedTransitionIsFlagged() {
        ItsLocation src = new ItsLocation("b_call_3", Collections.singletonList("LI0"));
        ItsLocation tgt = new ItsLocation("b_call_4", Collections.singletonList("LI0"));
        ItsTransition t = new ItsTransition(src, tgt,
                Collections.<ItsLinearConstraint>emptyList(), 1, false);
        IntegerTransitionSystem its = new IntegerTransitionSystem("call", "b_call_3");
        its.addTransition(t);
        assertTrue(its.hasUnsupportedTransition());
    }

    // -----------------------------------------------------------------------

    private static Lincons1 eq(Environment env, String v1, int c1, String v2, int c2, int cst)
            throws ApronException {
        return cons(env, Lincons1.EQ, v1, c1, v2, c2, cst);
    }

    private static Lincons1 ge(Environment env, String v, int c, int cst) throws ApronException {
        Linexpr1 e = new Linexpr1(env);
        e.setCoeff(v, new MpqScalar(c));
        e.setCst(new MpqScalar(cst));
        return new Lincons1(Lincons1.SUPEQ, e);
    }

    private static Lincons1 cons(Environment env, int kind, String v1, int c1,
                                 String v2, int c2, int cst) throws ApronException {
        Linexpr1 e = new Linexpr1(env);
        e.setCoeff(v1, new MpqScalar(c1));
        e.setCoeff(v2, new MpqScalar(c2));
        e.setCst(new MpqScalar(cst));
        return new Lincons1(kind, e);
    }
}
