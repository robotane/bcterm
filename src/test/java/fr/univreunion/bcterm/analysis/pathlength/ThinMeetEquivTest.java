package fr.univreunion.bcterm.analysis.pathlength;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

import apron.Environment;
import apron.Lincons1;
import apron.Linexpr1;
import apron.Linterm1;
import apron.MpqScalar;

/**
 * Equivalence check for the thin-meet seqCompose path (-Dbcterm.thinMeet): on a wide frame
 * (> LOCALS_TRACKED locals), composing with the thin path must give the SAME relation as the
 * exact path — every constraint over the low (tracked) variables identical, the high locals ⊤
 * either way. A fast A/B in one JVM, so the env arithmetic can be debugged without 160s corpus runs.
 */
public class ThinMeetEquivTest {

    /** lo_a - lo_b - c = 0 over env (an equality linking two vars with an offset). */
    private static Lincons1 eq(Environment env, String a, String b, int c) {
        Linexpr1 e = new Linexpr1(env, new Linterm1[]{
                new Linterm1(a, new MpqScalar(1)),
                new Linterm1(b, new MpqScalar(-1))}, new MpqScalar(-c));
        return new Lincons1(Lincons1.EQ, e);
    }

    /** A wide relation PL_{w,1 -> w,1} with the given constraints; w = 12 > LOCALS_TRACKED (8). */
    private static PLPolyhedron wide(Lincons1[] cs) {
        return PLPolyhedron.of(12, 1, 12, 1, cs);
    }

    private static Set<String> linconStrings(PLPolyhedron p) {
        Set<String> s = new HashSet<String>();
        for (Lincons1 c : p.toLincons()) s.add(c.toString());
        return s;
    }

    /** Both compositions, exact then thin, on independent copies. */
    private PLPolyhedron[] composeBoth(PLPolyhedron a, PLPolyhedron b) {
        boolean saved = PLPolyhedron.THIN_MEET;
        try {
            PLPolyhedron.THIN_MEET = false;
            PLPolyhedron exact = a.copy().seqCompose(b.copy());
            PLPolyhedron.THIN_MEET = true;
            PLPolyhedron thin = a.copy().seqCompose(b.copy());
            assertEquals("li", exact.getLi(), thin.getLi());
            assertEquals("lo", exact.getLo(), thin.getLo());
            assertEquals("so", exact.getSo(), thin.getSo());
            return new PLPolyhedron[]{exact, thin};
        } finally {
            PLPolyhedron.THIN_MEET = saved;
        }
    }

    /** Thin must equal exact exactly (used where no constraint bridges a high local slot). */
    private void assertThinEqualsExact(PLPolyhedron a, PLPolyhedron b) {
        PLPolyhedron[] r = composeBoth(a, b);
        assertEquals("thin must equal exact relation",
                linconStrings(r[0]), linconStrings(r[1]));
    }

    /** Thin must be a SOUND over-approximation of exact (exact ⊑ thin): it may only forget
     *  constraints (bridge-through-high-local), never add points exact excludes — so a proof of
     *  well-foundedness over thin still implies it over exact. */
    private void assertThinOverApproximatesExact(PLPolyhedron a, PLPolyhedron b) {
        PLPolyhedron[] r = composeBoth(a, b);
        assertTrue("thin must be a sound over-approximation of exact (exact must be included in thin)",
                r[0].leq(r[1]));
    }

    /** Low vars only: lo_k = li_k for the low block; high locals unconstrained. */
    @Test
    public void lowOnlyIdentityComposes() {
        Environment env = null;
        try { env = PLPolyhedron.buildEnv(12, 1, 12, 1); } catch (Exception e) { throw new RuntimeException(e); }
        Lincons1[] cs = new Lincons1[]{
                eq(env, "lo0", "li0", 0),
                eq(env, "lo1", "li1", 0),
                eq(env, "so0", "li0", 0)};
        assertThinEqualsExact(wide(cs), wide(cs));
    }

    /** Bridging through a HIGH local: lo0 (low) = li10 (high), lo10 (high) = li1 (low). Exact derives
     *  lo0 = li1 by eliminating the high chain across the meet; thin forgets the high dims before the
     *  meet so the bridge is lost — it must over-approximate (give ⊤ on lo0, never a wrong constraint). */
    @Test
    public void bridgeThroughHighLocalStaysSound() {
        Environment env = null;
        try { env = PLPolyhedron.buildEnv(12, 1, 12, 1); } catch (Exception e) { throw new RuntimeException(e); }
        Lincons1[] cs = new Lincons1[]{
                eq(env, "lo0", "li10", 0),   // low output bound to a high local
                eq(env, "lo10", "li1", 0)};  // high output bound to a low input
        assertThinOverApproximatesExact(wide(cs), wide(cs));
    }

    /** Sanity: the exact path itself yields the expected identity composition, so the A/B baseline is real. */
    @Test
    public void exactBaselineIsIdentity() {
        Environment env = null;
        try { env = PLPolyhedron.buildEnv(12, 1, 12, 1); } catch (Exception e) { throw new RuntimeException(e); }
        Lincons1[] cs = new Lincons1[]{ eq(env, "lo0", "li0", 0), eq(env, "lo1", "li1", 0) };
        boolean saved = PLPolyhedron.THIN_MEET;
        try {
            PLPolyhedron.THIN_MEET = false;
            PLPolyhedron r = wide(cs).seqCompose(wide(cs));
            Set<String> s = linconStrings(r);
            assertTrue("expected lo0=li0 to survive identity;id compose, got " + s,
                    s.toString().contains("li0") && s.toString().contains("lo0"));
        } finally {
            PLPolyhedron.THIN_MEET = saved;
        }
    }
}
