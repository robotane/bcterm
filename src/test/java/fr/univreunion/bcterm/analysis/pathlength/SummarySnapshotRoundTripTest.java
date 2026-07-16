package fr.univreunion.bcterm.analysis.pathlength;

import static org.junit.Assert.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

import apron.Environment;
import apron.Lincons1;
import apron.Linexpr1;
import apron.Linterm1;
import apron.MpqScalar;

/**
 * Byte-identity A/B for the process-portable summary snapshot ({@link PLPolyhedron#toSerial}/
 * {@link PLPolyhedron#fromSerial}) — the wire form the 3-process pre-pass ships from the summary
 * fixpoint (P1) to the fragment builders (P2). A summary rebuilt from its snapshot must carry the
 * SAME dimension signature and the SAME constraint set as the original, both after an in-memory
 * round-trip and after a real Java serialisation across a (simulated) process boundary — otherwise
 * a composition against the shipped summary would diverge from one against the original. Asserted
 * across the same spread of frame shapes as {@link Abs0ComposeEquivTest}: narrow, wide beyond the
 * §8 cap, no-rename, asymmetric arities, and the bottom relation.
 */
public class SummarySnapshotRoundTripTest {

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

    private static PLPolyhedron serialiseThenRebuild(PLPolyhedron.SerForm f) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ObjectOutputStream oos = new ObjectOutputStream(bos)) { oos.writeObject(f); }
            Object back;
            try (ObjectInputStream ois =
                    new ObjectInputStream(new ByteArrayInputStream(bos.toByteArray()))) {
                back = ois.readObject();
            }
            return PLPolyhedron.fromSerial((PLPolyhedron.SerForm) back);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** Snapshot {@code p}, rebuild it two ways (in-memory and through real Java serialisation), and
     *  assert both rebuilds are byte-identical to the original — same dims, same constraint set. */
    private void assertRoundTrips(String tag, PLPolyhedron p) {
        PLPolyhedron.SerForm f = p.toSerial();
        for (String how : new String[]{"in-memory", "serialised"}) {
            PLPolyhedron r = how.equals("in-memory") ? PLPolyhedron.fromSerial(f)
                                                     : serialiseThenRebuild(f);
            String t = tag + " [" + how + "]";
            assertEquals(t + " li", p.getLi(), r.getLi());
            assertEquals(t + " si", p.getSi(), r.getSi());
            assertEquals(t + " lo", p.getLo(), r.getLo());
            assertEquals(t + " so", p.getSo(), r.getSo());
            assertEquals(t + " relation", linconStrings(p), linconStrings(r));
        }
    }

    @Test
    public void narrowIdentity() {
        Environment e = env(2, 1, 2, 1);
        Lincons1[] cs = { eq(e, "lo0", "li0", 0), eq(e, "lo1", "li1", -1), eq(e, "so0", "li0", 0) };
        assertRoundTrips("narrow", PLPolyhedron.of(2, 1, 2, 1, cs));
    }

    @Test
    public void wideFrameBeyondCap() {
        Environment e = env(12, 1, 12, 1);
        Lincons1[] cs = {
                eq(e, "lo0", "li0", 0), eq(e, "lo1", "li1", -1),
                ge(e, "lo2", "li2", 0), eq(e, "so0", "li0", 0),
                eq(e, "lo10", "li10", 0) };
        assertRoundTrips("wide", PLPolyhedron.of(12, 1, 12, 1, cs));
    }

    @Test
    public void noRenameShapes() {
        Environment ea = env(2, 0, 0, 1);
        Lincons1[] ca = { ge(ea, "so0", "li0", 0) };
        assertRoundTrips("no-out", PLPolyhedron.of(2, 0, 0, 1, ca));
        Environment eb = env(0, 1, 3, 1);
        Lincons1[] cb = { eq(eb, "lo0", "si0", 0), ge(eb, "so0", "si0", 1) };
        assertRoundTrips("no-in", PLPolyhedron.of(0, 1, 3, 1, cb));
    }

    @Test
    public void asymmetricArities() {
        Environment ea = env(3, 2, 5, 1);
        Lincons1[] ca = { eq(ea, "lo0", "li0", 0), ge(ea, "lo4", "li2", -2), eq(ea, "so0", "si1", 0) };
        assertRoundTrips("asym", PLPolyhedron.of(3, 2, 5, 1, ca));
    }

    @Test
    public void topAndBottom() {
        assertRoundTrips("top", PLPolyhedron.top(2, 1, 2, 1));
        assertRoundTrips("bottom", PLPolyhedron.bottom(2, 1, 2, 1));
    }
}
