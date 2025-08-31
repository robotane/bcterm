package fr.univreunion.bcterm.analysis.pathlength;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import apron.ApronException;
import apron.Environment;
import apron.Lincons1;
import apron.Linexpr1;
import apron.Linterm1;
import apron.MpqScalar;

/**
 * Validates key denotations from Spoto-Mesnard-Payet TOPLAS 2010.
 *
 * <p>Tests cover Def 37 transfer functions and the sequential composition of
 * Def 29 (Example 45 style: a linked-list traversal whose path lengths
 * provably decrease at each getfield step).
 *
 * <p>Reference: Spoto, Mesnard, Payet — "A Termination Analyser for Java
 * Bytecode Based on Path-Length", TOPLAS 32(3), 2010.
 */
public class ExampleSpotoMesnardPayetTest {

    // -----------------------------------------------------------------------
    // Def 37 — instruction denotations
    // -----------------------------------------------------------------------

    /**
     * {@code new κ}: a freshly allocated object has path length 1 (Def 24/37:
     * {@code len = 1 + max(∅) = 1}).  For frame (n=1, m=0) → (n=1, m=1): {@code so_0 = 1}.
     */
    @Test
    public void testNew_freshObjectOne() throws ApronException {
        PLPolyhedron p = PathLengthDenotation.denotNew(1, 0, null);
        Environment env = p.getEnvironment();

        // so_0 = 1  (so_0 >= 1 AND so_0 <= 1)
        Lincons1 ge1 = new Lincons1(Lincons1.SUPEQ,
                new Linexpr1(env, new Linterm1[]{new Linterm1("so0", new MpqScalar(1))},
                        new MpqScalar(-1)));
        Lincons1 le1 = new Lincons1(Lincons1.SUPEQ,
                new Linexpr1(env, new Linterm1[]{new Linterm1("so0", new MpqScalar(-1))},
                        new MpqScalar(1)));
        assertTrue("so_0 >= 1", p.satisfies(ge1));
        assertTrue("so_0 <= 1", p.satisfies(le1));

        // local lo_0 = li_0 (unchanged)
        assertTrue("lo_0 = li_0", p.satisfies(makeEq(env, "lo0", "li0")));
    }

    /**
     * {@code load i}: stack top becomes local path length.
     * For frame (n=2, m=1), load 0: {@code so_1 = li_0}.
     */
    @Test
    public void testLoad_pushesLocalPathLength() throws ApronException {
        PLPolyhedron p = PathLengthDenotation.denotLoad(2, 1, 0, null);
        Environment env = p.getEnvironment();

        // so_1 = li_0
        assertTrue("so_1 = li_0", p.satisfies(makeEq(env, "so1", "li0")));

        // so_0 = si_0 (stack below top unchanged)
        assertTrue("so_0 = si_0", p.satisfies(makeEq(env, "so0", "si0")));

        // lo_j = li_j for all j (all locals unchanged by load)
        assertTrue("lo_0 = li_0", p.satisfies(makeEq(env, "lo0", "li0")));
        assertTrue("lo_1 = li_1", p.satisfies(makeEq(env, "lo1", "li1")));
    }

    /**
     * {@code store i}: local gets top-of-stack path length.
     * For frame (n=2, m=2), store 1: {@code lo_1 = si_1}, stack shrinks by 1.
     */
    @Test
    public void testStore_setsLocal() throws ApronException {
        PLPolyhedron p = PathLengthDenotation.denotStore(2, 2, 1, null);
        Environment env = p.getEnvironment();

        // lo_1 = si_1 (top of input stack stored into local 1)
        assertTrue("lo_1 = si_1", p.satisfies(makeEq(env, "lo1", "si1")));

        // lo_0 = li_0 (local 0 unchanged)
        assertTrue("lo_0 = li_0", p.satisfies(makeEq(env, "lo0", "li0")));

        // so_0 = si_0 (remaining stack position unchanged)
        assertTrue("so_0 = si_0", p.satisfies(makeEq(env, "so0", "si0")));
    }

    /**
     * {@code dup}: top of stack is copied.
     * For frame (n=1, m=2), dup: {@code so_2 = si_1}, {@code so_1 = si_1}.
     */
    @Test
    public void testDup_copiesToTop() throws ApronException {
        PLPolyhedron p = PathLengthDenotation.denotDup(1, 2, null);
        Environment env = p.getEnvironment();

        // so_2 = si_1 (new copy at top)
        assertTrue("so_2 = si_1", p.satisfies(makeEq(env, "so2", "si1")));

        // so_1 = si_1 (original unchanged)
        assertTrue("so_1 = si_1", p.satisfies(makeEq(env, "so1", "si1")));

        // so_0 = si_0 (rest of stack unchanged)
        assertTrue("so_0 = si_0", p.satisfies(makeEq(env, "so0", "si0")));
    }

    /**
     * {@code const n}: integer constant has path length 0.
     * For frame (n=1, m=1): {@code so_1 = 0}.
     */
    @Test
    public void testConst_integerZeroPathLength() throws ApronException {
        PLPolyhedron p = PathLengthDenotation.denotConst(1, 1, null);
        Environment env = p.getEnvironment();

        assertTrue("so_1 >= 0", p.satisfies(makeGeqZero(env, "so1")));
        assertTrue("so_1 <= 0 (= 0)", p.satisfies(makeLeqZero(env, "so1")));

        // so_0 = si_0 (existing stack unchanged)
        assertTrue("so_0 = si_0", p.satisfies(makeEq(env, "so0", "si0")));
    }

    /**
     * {@code getfield f}: field access strictly decreases path length.
     * For frame (n=1, m=1): {@code so_0 ≤ si_0 - 1}.
     *
     * <p>This is the key constraint for termination: traversing a field
     * always leads to a strictly shorter heap path.  It directly corresponds
     * to the decreasing norm used in Def 37 (p.31).
     */
    @Test
    public void testGetfield_pathLengthDecreases() throws ApronException {
        PLPolyhedron p = PathLengthDenotation.denotGetfield(1, 1, null);
        Environment env = p.getEnvironment();

        // si_0 - so_0 - 1 >= 0  ↔  so_0 <= si_0 - 1
        Lincons1 decreasesBy1 = new Lincons1(Lincons1.SUPEQ,
                new Linexpr1(env,
                        new Linterm1[]{new Linterm1("si0", new MpqScalar(1)),
                                       new Linterm1("so0", new MpqScalar(-1))},
                        new MpqScalar(-1)));
        assertTrue("so_0 <= si_0 - 1 (field strictly shorter)", p.satisfies(decreasesBy1));

        // so_0 >= 0
        assertTrue("so_0 >= 0", p.satisfies(makeGeqZero(env, "so0")));

        // lo_0 = li_0 (locals unchanged)
        assertTrue("lo_0 = li_0", p.satisfies(makeEq(env, "lo0", "li0")));
    }

    // -----------------------------------------------------------------------
    // Sequential composition (;^PL) — Example 45 style
    // -----------------------------------------------------------------------

    /**
     * {@code load 0 ;^PL getfield f}: composing two instructions.
     *
     * <p>After {@code load 0} (frame n=1, m=0 → m=1): {@code so_0 = li_0}.
     * After {@code getfield} (frame n=1, m=1 → m=1): {@code so_0 ≤ si_0 - 1}.
     * Composed: {@code so_0 ≤ li_0 - 1} (field of local 0 has path length ≤ l_0 − 1).
     */
    @Test
    public void testSeqCompose_loadThenGetfield() throws ApronException {
        // load 0: (n=1, m=0) → (n=1, m=1),  so_0 = li_0
        PLPolyhedron load = PathLengthDenotation.denotLoad(1, 0, 0, null);

        // getfield: (n=1, m=1) → (n=1, m=1),  so_0 ≤ si_0 - 1
        PLPolyhedron gf = PathLengthDenotation.denotGetfield(1, 1, null);

        // Compose: (n=1, m=0) → (n=1, m=1)
        PLPolyhedron composed = load.seqCompose(gf);

        // After composition: so_0 ≤ li_0 - 1
        Environment env = composed.getEnvironment();
        Lincons1 fieldLtLocal = new Lincons1(Lincons1.SUPEQ,
                new Linexpr1(env,
                        new Linterm1[]{new Linterm1("li0", new MpqScalar(1)),
                                       new Linterm1("so0", new MpqScalar(-1))},
                        new MpqScalar(-1)));
        assertTrue("after load 0; getfield: so_0 <= li_0 - 1", composed.satisfies(fieldLtLocal));

        // so_0 >= 0
        assertTrue("so_0 >= 0", composed.satisfies(makeGeqZero(env, "so0")));
    }

    /**
     * Non-trivial composition: {@code load 0 ;^PL getfield ;^PL getfield}.
     * Should produce {@code so_0 ≤ li_0 - 2}.
     */
    @Test
    public void testSeqCompose_loadThenTwoGetfields() throws ApronException {
        PLPolyhedron load = PathLengthDenotation.denotLoad(1, 0, 0, null);
        PLPolyhedron gf1  = PathLengthDenotation.denotGetfield(1, 1, null);
        PLPolyhedron gf2  = PathLengthDenotation.denotGetfield(1, 1, null);

        PLPolyhedron composed = load.seqCompose(gf1).seqCompose(gf2);

        // so_0 ≤ li_0 - 2
        Environment env = composed.getEnvironment();
        Lincons1 twoStepsDown = new Lincons1(Lincons1.SUPEQ,
                new Linexpr1(env,
                        new Linterm1[]{new Linterm1("li0", new MpqScalar(1)),
                                       new Linterm1("so0", new MpqScalar(-1))},
                        new MpqScalar(-2)));
        assertTrue("after load; getfield; getfield: so_0 <= li_0 - 2",
                composed.satisfies(twoStepsDown));
    }

    /**
     * PLPolyhedron lattice sanity: bottom ⊑ top, top ⊄ bottom.
     */
    @Test
    public void testLattice_orderSanity() {
        PLPolyhedron bot = PLPolyhedron.bottom(1, 1, 1, 1);
        PLPolyhedron top = PLPolyhedron.top(1, 1, 1, 1);

        assertTrue("⊥ ⊑ ⊤", bot.leq(top));
        assertFalse("⊤ ⊄ ⊥", top.leq(bot));
        assertTrue("⊥.isBottom()", bot.isBottom());
        assertFalse("⊤.isBottom()", top.isBottom());
        assertFalse("⊥.isTop()", bot.isTop());
        assertTrue("⊤.isTop()", top.isTop());
    }

    /**
     * Join (convex hull) is an upper bound: both arguments ⊑ their join.
     */
    @Test
    public void testJoin_upperBound() {
        PLPolyhedron p1 = PathLengthDenotation.denotLoad(1, 0, 0, null);
        PLPolyhedron bot = PLPolyhedron.bottom(1, 0, 1, 1);
        PLPolyhedron joined = p1.join(bot);

        assertTrue("p1 ⊑ p1 ⊔ ⊥", p1.leq(joined));
        assertTrue("⊥ ⊑ p1 ⊔ ⊥", bot.leq(joined));
    }

    /**
     * Widening produces a result that is ⊒ both arguments.
     */
    @Test
    public void testWidening_monotone() {
        PLPolyhedron a = PLPolyhedron.bottom(1, 1, 1, 1);
        PLPolyhedron b = PathLengthDenotation.denotGetfield(1, 1, null);
        PLPolyhedron widened = a.widen(b);

        assertTrue("a ⊑ a ∇ b", a.leq(widened));
        assertTrue("b ⊑ a ∇ b", b.leq(widened));
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private static Lincons1 makeEq(Environment env, String v1, String v2) throws ApronException {
        return new Lincons1(Lincons1.EQ,
                new Linexpr1(env,
                        new Linterm1[]{new Linterm1(v1, new MpqScalar(1)),
                                       new Linterm1(v2, new MpqScalar(-1))},
                        new MpqScalar(0)));
    }

    private static Lincons1 makeGeqZero(Environment env, String v) throws ApronException {
        return new Lincons1(Lincons1.SUPEQ,
                new Linexpr1(env, new Linterm1[]{new Linterm1(v, new MpqScalar(1))},
                        new MpqScalar(0)));
    }

    private static Lincons1 makeLeqZero(Environment env, String v) throws ApronException {
        return new Lincons1(Lincons1.SUPEQ,
                new Linexpr1(env, new Linterm1[]{new Linterm1(v, new MpqScalar(-1))},
                        new MpqScalar(0)));
    }
}
