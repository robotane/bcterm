package fr.univreunion.bcterm.analysis.pathlength;

import static org.junit.Assert.assertEquals;

import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

import apron.Environment;
import apron.Lincons1;
import apron.Linexpr1;
import apron.Linterm1;
import apron.MpqScalar;

/**
 * Byte-identity A/B for the Abstract0 composition fast path (-Dbcterm.abs0Compose): for the same
 * inputs, {@link PLPolyhedron#seqCompose} must return the SAME relation whether it runs the default
 * Abstract1 path or the Abstract0 replay — the latter merely applies, at the integer-dimension
 * level, the very {@code Dimperm}/{@code Dimchange} maps Apron derives from the environments. We
 * assert equality of the produced constraint set across a spread of frame shapes (narrow, wide
 * beyond LOCALS_TRACKED so the §8 cap / thin project / re-expand all fire, no-rename, asymmetric
 * arities) and under both thin and exact meet. A single JVM A/B, so the dimension arithmetic is
 * debuggable without a corpus run; the whole-jar Kitten A/B is the field validation on top.
 */
public class Abs0ComposeEquivTest {

    private static Environment env(int li, int si, int lo, int so) {
        try { return PLPolyhedron.buildEnv(li, si, lo, so); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    /** a - b - c = 0 over env. */
    private static Lincons1 eq(Environment e, String a, String b, int c) {
        return new Lincons1(Lincons1.EQ, new Linexpr1(e, new Linterm1[]{
                new Linterm1(a, new MpqScalar(1)), new Linterm1(b, new MpqScalar(-1))}, new MpqScalar(-c)));
    }

    /** a - b - c >= 0 over env. */
    private static Lincons1 ge(Environment e, String a, String b, int c) {
        return new Lincons1(Lincons1.SUPEQ, new Linexpr1(e, new Linterm1[]{
                new Linterm1(a, new MpqScalar(1)), new Linterm1(b, new MpqScalar(-1))}, new MpqScalar(-c)));
    }

    private static Set<String> linconStrings(PLPolyhedron p) {
        Set<String> s = new HashSet<String>();
        for (Lincons1 c : p.toLincons()) s.add(c.toString());
        return s;
    }

    /** Compose a;b under the default path and the abs0 path (independent copies) and assert equality,
     *  once with thin meet and once with exact meet. */
    private void assertAbs0EqualsDefault(PLPolyhedron a, PLPolyhedron b) {
        boolean savedAbs0 = PLPolyhedron.ABS0_COMPOSE;
        boolean savedThin = PLPolyhedron.THIN_MEET;
        try {
            for (boolean thin : new boolean[]{true, false}) {
                PLPolyhedron.THIN_MEET = thin;
                PLPolyhedron.ABS0_COMPOSE = false;
                PLPolyhedron def = a.copy().seqCompose(b.copy());
                PLPolyhedron.ABS0_COMPOSE = true;
                PLPolyhedron ab0 = a.copy().seqCompose(b.copy());
                String tag = "thin=" + thin;
                assertEquals(tag + " li", def.getLi(), ab0.getLi());
                assertEquals(tag + " si", def.getSi(), ab0.getSi());
                assertEquals(tag + " lo", def.getLo(), ab0.getLo());
                assertEquals(tag + " so", def.getSo(), ab0.getSo());
                assertEquals(tag + " relation", linconStrings(def), linconStrings(ab0));
            }
        } finally {
            PLPolyhedron.ABS0_COMPOSE = savedAbs0;
            PLPolyhedron.THIN_MEET = savedThin;
        }
    }

    /** Narrow square frame, plain identity chain. */
    @Test
    public void narrowIdentity() {
        Environment e = env(2, 1, 2, 1);
        Lincons1[] cs = { eq(e, "lo0", "li0", 0), eq(e, "lo1", "li1", -1), eq(e, "so0", "li0", 0) };
        assertAbs0EqualsDefault(PLPolyhedron.of(2, 1, 2, 1, cs), PLPolyhedron.of(2, 1, 2, 1, cs));
    }

    /** Wide frame (> LOCALS_TRACKED = 8): exercises the §8 cap, thin project and re-expand. */
    @Test
    public void wideFrameCapAndReexpand() {
        Environment e = env(12, 1, 12, 1);
        Lincons1[] cs = {
                eq(e, "lo0", "li0", 0), eq(e, "lo1", "li1", -1),
                ge(e, "lo2", "li2", 0), eq(e, "so0", "li0", 0),
                eq(e, "lo10", "li10", 0) };   // a high-slot constraint the cap forgets
        assertAbs0EqualsDefault(PLPolyhedron.of(12, 1, 12, 1, cs), PLPolyhedron.of(12, 1, 12, 1, cs));
    }

    /** Bridge through a high local: exact derives lo0=li1 across the meet, thin forgets it — the abs0
     *  path must match the default path in BOTH regimes. */
    @Test
    public void bridgeThroughHighLocal() {
        Environment e = env(12, 1, 12, 1);
        Lincons1[] cs = { eq(e, "lo0", "li10", 0), eq(e, "lo10", "li1", 0) };
        assertAbs0EqualsDefault(PLPolyhedron.of(12, 1, 12, 1, cs), PLPolyhedron.of(12, 1, 12, 1, cs));
    }

    /** No outputs on this / no inputs on other: the no-rename branches. this: PL_{2,0->0,1}; other must
     *  have other.li = this.lo = 0 and other.si = this.so = 1. */
    @Test
    public void noRenameBranches() {
        Environment ea = env(2, 0, 0, 1);
        Lincons1[] ca = { ge(ea, "so0", "li0", 0) };
        Environment eb = env(0, 1, 3, 1);
        Lincons1[] cb = { eq(eb, "lo0", "si0", 0), ge(eb, "so0", "si0", 1) };
        assertAbs0EqualsDefault(PLPolyhedron.of(2, 0, 0, 1, ca), PLPolyhedron.of(0, 1, 3, 1, cb));
    }

    /** Asymmetric arities: this PL_{3,2->5,1} ; other PL_{5,1->2,0}. */
    @Test
    public void asymmetricArities() {
        Environment ea = env(3, 2, 5, 1);
        Lincons1[] ca = { eq(ea, "lo0", "li0", 0), ge(ea, "lo4", "li2", -2), eq(ea, "so0", "si1", 0) };
        Environment eb = env(5, 1, 2, 0);
        Lincons1[] cb = { eq(eb, "lo0", "li0", 0), ge(eb, "lo1", "si0", 0), eq(eb, "lo1", "li4", -1) };
        assertAbs0EqualsDefault(PLPolyhedron.of(3, 2, 5, 1, ca), PLPolyhedron.of(5, 1, 2, 0, cb));
    }

    /** Empty (bottom) operand: composition must stay bottom identically on both paths. */
    @Test
    public void bottomOperand() {
        Environment e = env(2, 1, 2, 1);
        Lincons1[] cs = { eq(e, "lo0", "li0", 0) };
        PLPolyhedron top = PLPolyhedron.of(2, 1, 2, 1, cs);
        PLPolyhedron bot = PLPolyhedron.bottom(2, 1, 2, 1);
        assertAbs0EqualsDefault(top, bot);
        assertAbs0EqualsDefault(bot, top);
    }
}
