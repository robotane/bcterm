package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import apron.ApronException;
import apron.Environment;
import apron.Lincons1;
import apron.Linexpr1;
import apron.Linterm1;
import apron.MpqScalar;

import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;

/**
 * Isolated validation of {@link PolyClpRelationBuilder#composeCall} — the Def
 * 50/51 {@code extend^PL} call composition that will replace the CLP delegation
 * (clause 5 {@code m_callee} + {@code _ft}) in the main builder.
 *
 * <p>These tests pin the <em>headline</em> property the {@code _ft} delegation
 * path loses: after composing a callee's body summary into the pre-call block
 * relation, the call's result slot already carries the callee's return path
 * length. They are pure-polyhedron tests (no bytecode), so {@code composeCall}
 * can be wired into {@code build} later with confidence the composition is
 * faithful.
 */
public class ComposeCallTest {

    /**
     * A callee {@code f(this, other)} returning a value of length
     * {@code li0 + li1} (the append-base shape {@code RET ≤ len(this)+len(other)}),
     * composed at a site where the two actuals were just loaded from locals 0/1,
     * yields a post-call result {@code so0 = li0 + li1}. The {@code _ft} path
     * leaves this slot free.
     */
    @Test
    public void resultLengthThreadsThroughFromSummary() throws ApronException {
        // Callee summary PL_{2,0 → 2,1}: so0 = li0 + li1, lo0 = li0, lo1 = li1.
        Environment cenv = env(2, 0, 2, 1);
        PLPolyhedron summary = PLPolyhedron.of(2, 0, 2, 1, new Lincons1[]{
                sumEq(cenv, "so0", "li0", "li1"),
                eq(cenv, "lo0", "li0"),
                eq(cenv, "lo1", "li1"),
                nonneg(cenv, "li0"), nonneg(cenv, "li1")
        });

        // Pre-call state PL_{2,0 → 2,2}: two locals loaded as the two actuals.
        Environment senv = env(2, 0, 2, 2);
        PLPolyhedron state = PLPolyhedron.of(2, 0, 2, 2, new Lincons1[]{
                eq(senv, "so0", "li0"),   // receiver actual = local 0
                eq(senv, "so1", "li1"),   // param actual    = local 1
                eq(senv, "lo0", "li0"),
                eq(senv, "lo1", "li1"),
                nonneg(senv, "li0"), nonneg(senv, "li1")
        });

        PLPolyhedron post = PolyClpRelationBuilder.composeCall(
                state, /*n=*/2, /*p=*/1, /*calleeNonVoid=*/true, summary,
                Collections.<Integer>emptySet(),         // callee mutates no param
                Collections.<Integer, Integer>emptyMap(),
                Collections.<Integer, Integer>emptyMap());

        assertEquals("output locals", 2, post.getLo());
        assertEquals("output stack x+so_c = 0+1", 1, post.getSo());
        assertTrue("result carries the callee return length: so0 = li0 + li1",
                post.satisfies(sumEq(post.getEnvironment(), "so0", "li0", "li1")));
    }

    /** With no usable summary the composition is conservative: result unconstrained but sound. */
    @Test
    public void conservativeWhenSummaryAbsent() throws ApronException {
        Environment senv = env(2, 0, 2, 2);
        PLPolyhedron state = PLPolyhedron.of(2, 0, 2, 2, new Lincons1[]{
                eq(senv, "so0", "li0"), eq(senv, "so1", "li1"),
                nonneg(senv, "li0"), nonneg(senv, "li1")
        });

        PLPolyhedron post = PolyClpRelationBuilder.composeCall(
                state, 2, 1, true, /*summary=*/null,
                Collections.<Integer>emptySet(),
                Collections.<Integer, Integer>emptyMap(),
                Collections.<Integer, Integer>emptyMap());

        assertEquals(2, post.getLo());
        assertEquals(1, post.getSo());
        assertFalse("conservative result is empty", post.isBottom());
        assertFalse("no spurious so0 = li0 + li1 without a summary",
                post.satisfies(sumEq(post.getEnvironment(), "so0", "li0", "li1")));
    }

    /** A void callee yields the right frame: output stack = x (non-arg survivors only). */
    @Test
    public void voidCalleeFrameArithmetic() throws ApronException {
        // state PL_{1,0 → 1,3}: x=1 survivor (so0) + 2 actuals (so1, so2).
        Environment senv = env(1, 0, 1, 3);
        PLPolyhedron state = PLPolyhedron.of(1, 0, 1, 3, new Lincons1[]{
                eq(senv, "so0", "li0"), eq(senv, "so1", "li0"), eq(senv, "so2", "li0"),
                nonneg(senv, "li0")
        });
        // Void callee that mutates nothing, PL_{2,0 → 2,0}: lo0 = li0, lo1 = li1.
        Environment cenv = env(2, 0, 2, 0);
        PLPolyhedron summary = PLPolyhedron.of(2, 0, 2, 0, new Lincons1[]{
                eq(cenv, "lo0", "li0"), eq(cenv, "lo1", "li1"),
                nonneg(cenv, "li0"), nonneg(cenv, "li1")
        });

        PLPolyhedron post = PolyClpRelationBuilder.composeCall(
                state, 1, 1, false, summary,
                Collections.<Integer>emptySet(),
                Collections.<Integer, Integer>emptyMap(),
                Collections.<Integer, Integer>emptyMap());

        assertEquals("output locals", 1, post.getLo());
        assertEquals("output stack x+0 = 1", 1, post.getSo());
        assertTrue("US preserves the non-arg survivor: so0 = li0",
                post.satisfies(eq(post.getEnvironment(), "so0", "li0")));
    }

    /** A malformed frame (output stack &lt; p+1 actuals) is left unchanged (sound). */
    @Test
    public void malformedFrameReturnsStateUnchanged() throws ApronException {
        Environment senv = env(1, 0, 1, 1);
        PLPolyhedron state = PLPolyhedron.of(1, 0, 1, 1, new Lincons1[]{
                eq(senv, "so0", "li0"), nonneg(senv, "li0")
        });
        // p=1 needs 2 actuals but state.so = 1 → x = -1.
        PLPolyhedron post = PolyClpRelationBuilder.composeCall(
                state, 1, 1, true, null,
                Collections.<Integer>emptySet(),
                Collections.<Integer, Integer>emptyMap(),
                Collections.<Integer, Integer>emptyMap());

        assertSame("malformed frame returns the input state unchanged", state, post);
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    /** Environment matching PLPolyhedron.buildEnv's {li*, si*, lo*, so*} order. */
    private static Environment env(int li, int si, int lo, int so) {
        List<String> vars = new ArrayList<String>();
        for (int k = 0; k < li; k++) vars.add("li" + k);
        for (int k = 0; k < si; k++) vars.add("si" + k);
        for (int k = 0; k < lo; k++) vars.add("lo" + k);
        for (int k = 0; k < so; k++) vars.add("so" + k);
        return new Environment(new String[0], vars.toArray(new String[0]));
    }

    /** {@code a - b = 0}. */
    private static Lincons1 eq(Environment env, String a, String b) throws ApronException {
        return new Lincons1(Lincons1.EQ, new Linexpr1(env,
                new Linterm1[]{new Linterm1(a, new MpqScalar(1)),
                               new Linterm1(b, new MpqScalar(-1))},
                new MpqScalar(0)));
    }

    /** {@code a - b - c = 0}  (i.e. {@code a = b + c}). */
    private static Lincons1 sumEq(Environment env, String a, String b, String c) throws ApronException {
        return new Lincons1(Lincons1.EQ, new Linexpr1(env,
                new Linterm1[]{new Linterm1(a, new MpqScalar(1)),
                               new Linterm1(b, new MpqScalar(-1)),
                               new Linterm1(c, new MpqScalar(-1))},
                new MpqScalar(0)));
    }

    /** {@code v ≥ 0}. */
    private static Lincons1 nonneg(Environment env, String v) throws ApronException {
        return new Lincons1(Lincons1.SUPEQ, new Linexpr1(env,
                new Linterm1[]{new Linterm1(v, new MpqScalar(1))}, new MpqScalar(0)));
    }
}
