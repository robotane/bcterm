package fr.univreunion.bcterm.analysis.pathlength;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import apron.Environment;
import apron.Lincons1;
import apron.Linexpr1;
import apron.Linterm1;
import apron.MpqScalar;

/**
 * {@link PLPolyhedron#projectActualsOntoInputs} maps a caller's forward path-length state onto
 * the precondition its call site imposes on the callee's input locals: the top {@code count}
 * output-stack slots {@code so_x … } become the callee inputs {@code li_0 …}, everything else
 * dropped. This is the per-site fact Plan A joins across call sites into a closed-world
 * numeric precondition.
 */
public class ProjectActualsOntoInputsTest {

    /** {@code v >= c}  (v - c >= 0) over env. */
    private static Lincons1 ge(Environment env, String v, int c) {
        return new Lincons1(Lincons1.SUPEQ, new Linexpr1(env,
                new Linterm1[]{ new Linterm1(v, new MpqScalar(1)) }, new MpqScalar(-c)));
    }

    /** {@code v = c}  (v - c = 0) over env. */
    private static Lincons1 eq(Environment env, String v, int c) {
        return new Lincons1(Lincons1.EQ, new Linexpr1(env,
                new Linterm1[]{ new Linterm1(v, new MpqScalar(1)) }, new MpqScalar(-c)));
    }

    /** Whether the result entails {@code li_slot >= c}. */
    private static boolean entailsGe(PLPolyhedron p, int slot, int c) {
        Environment env = p.getEnvironment();
        return p.satisfies(ge(env, "li" + slot, c));
    }

    /** Whether the result entails {@code li_slot = c}. */
    private static boolean entailsEq(PLPolyhedron p, int slot, int c) {
        Environment env = p.getEnvironment();
        return p.satisfies(eq(env, "li" + slot, c));
    }

    /** A state PL_{2,0 -> 2,3} with the actuals at so1 (>= 5) and so2 (= 0); so0 is irrelevant. */
    @Test
    public void keepsAndRenamesActualSlots() {
        Environment env;
        try { env = PLPolyhedron.buildEnv(2, 0, 2, 3); } catch (Exception e) { throw new RuntimeException(e); }
        PLPolyhedron state = PLPolyhedron.of(2, 0, 2, 3, new Lincons1[]{
                ge(env, "so1", 5),
                eq(env, "so2", 0),
                eq(env, "so0", 99)});   // must be dropped (not an actual at x=1,count=2)

        // Call site: stack height before the two actuals is x = 1; they sit at so1, so2.
        PLPolyhedron pre = state.projectActualsOntoInputs(1, 2);

        assertTrue("li0 should carry so1's bound (>= 5)", entailsGe(pre, 0, 5));
        assertTrue("li1 should carry so2's value (= 0)", entailsEq(pre, 1, 0));
        // The dropped slot so0 (= 99) must not have leaked into any kept input.
        assertFalse("li0 must not be pinned to the dropped so0 value", entailsEq(pre, 0, 99));
        assertFalse("result must not be empty", pre.isBottom());
    }

    /** count <= 0 (e.g. a no-actual call) yields the universe: no precondition. */
    @Test
    public void emptyActualsIsTop() {
        PLPolyhedron state = PLPolyhedron.top(1, 0, 1, 1);
        PLPolyhedron pre = state.projectActualsOntoInputs(0, 0);
        assertTrue("no actuals => no precondition (top)", pre.isTop());
    }
}
