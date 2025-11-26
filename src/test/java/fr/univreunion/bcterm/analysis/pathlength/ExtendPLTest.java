package fr.univreunion.bcterm.analysis.pathlength;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import apron.ApronException;
import apron.Environment;
import apron.Lincons1;
import apron.Linexpr1;
import apron.Linterm1;
import apron.MpqScalar;

/**
 * Validates {@link ExtendPL} (Def 44, Spoto-Mesnard-Payet TOPLAS 2010, pp.39-40).
 *
 * <p>Each test exercises one or more of the four auxiliary constraint sets:
 * <ul>
 *   <li>US — unchanged non-arg stack position (no sharing with modified params)</li>
 *   <li>MSA — definite stack alias to unmodified callee param</li>
 *   <li>UL — unchanged caller local (no sharing with modified params)</li>
 *   <li>MLA — definite local alias to unmodified callee param</li>
 * </ul>
 */
public class ExtendPLTest {

    // -----------------------------------------------------------------------
    // Conservative extend (US = UL = MSA = MLA = ∅)
    // -----------------------------------------------------------------------

    /**
     * Conservative extend: callee returns a value strictly shorter than its argument.
     *
     * <p>Callee body (PL_{1,0 → 1,1}): {@code so0 ≤ li0 − 1} (getfield-like).
     * Caller: lq=1, x=0, p=0, sq=1.
     * After conservative extend: {@code so0 ≤ si0 − 1} in PL_{1,1 → 1,1}.
     */
    @Test
    public void testConservative_returnConstraintPropagated() throws ApronException {
        PLPolyhedron callee = buildCallee_getfieldLike();

        // conservative: lq=1, x=0, p=0
        PLPolyhedron result = ExtendPL.of(1, 0, 0, callee);
        Environment renv = result.getEnvironment();

        // so0 ≤ si0 − 1  ↔  si0 − so0 − 1 ≥ 0
        Lincons1 decreases = makeLinear(renv, "si0", 1, "so0", -1, -1);
        assertTrue("conservative: so0 ≤ si0 − 1", result.satisfies(decreases));

        // lo0 unconstrained (conservative: local might share with modified param 0)
        assertFalse("conservative: lo0 = li0 NOT forced", result.satisfies(makeEq(renv, "lo0", "li0")));
    }

    /**
     * Conservative extend with non-arg stack below the call: correct output dimensions.
     *
     * <p>Callee: void (PL_{1,0 → 1,0}), 1 arg. Caller: lq=1, sq=2 (x=1 non-arg element).
     * Result must be in PL_{1,2 → 1,1} (void callee, 1 non-arg stack element preserved).
     */
    @Test
    public void testConservative_voidCallee_correctDimensions() {
        // Callee: void, 1 param, no return
        PLPolyhedron callee = PLPolyhedron.top(1, 0, 1, 0);

        // conservative: lq=1, x=1, p=0, sq=2
        PLPolyhedron result = ExtendPL.of(1, 1, 0, callee);

        assertEquals("input locals", 1, result.getLi());
        assertEquals("input stack", 2, result.getSi());
        assertEquals("output locals", 1, result.getLo());
        assertEquals("output stack x+so=1+0", 1, result.getSo());
        assertFalse("not bottom", result.isBottom());
    }

    // -----------------------------------------------------------------------
    // Precise extend — UL (unchanged locals)
    // -----------------------------------------------------------------------

    /**
     * UL constraint: caller local preserved when it cannot share with any modified param.
     *
     * <p>Callee: void, 1 param (not modified).  Caller: lq=2, x=0, p=0, sq=1.
     * {@code localShares = ∅} → UL adds {@code lo0 = li0} and {@code lo1 = li1}.
     */
    @Test
    public void testUL_localPreservedWhenNoSharing() throws ApronException {
        // Callee: void, 1 param, no modification
        PLPolyhedron callee = PLPolyhedron.top(1, 0, 1, 0);

        PLPolyhedron result = ExtendPL.of(
                2, 0, 0, callee,
                Collections.emptySet(),    // modifiedParams = ∅
                Collections.emptySet(),    // stackShares = ∅ (x=0)
                Collections.emptySet(),    // localShares = ∅ → UL fires for both locals
                Collections.emptyMap(),
                Collections.emptyMap());

        Environment renv = result.getEnvironment();
        assertTrue("UL: lo0 = li0", result.satisfies(makeEq(renv, "lo0", "li0")));
        assertTrue("UL: lo1 = li1", result.satisfies(makeEq(renv, "lo1", "li1")));
    }

    // -----------------------------------------------------------------------
    // Precise extend — MLA (local alias to unmodified param)
    // -----------------------------------------------------------------------

    /**
     * MLA + UL: caller local aliased to unmodified callee param gets bound through T-var.
     *
     * <p>Callee: identity (PL_{1,0 → 1,1}): {@code so0 = li0, lo0 = li0}.
     * Caller: lq=1, x=0, p=0.  Local 0 is a definite alias of param 0 (unmodified).
     * MLA adds {@code Tl0 = li0}; after projection: {@code lo0 = li0} and {@code so0 = si0}.
     */
    @Test
    public void testMLA_localAliasedToUnmodifiedParam() throws ApronException {
        PLPolyhedron callee = buildCallee_identity();

        Map<Integer, Integer> localAliases = new HashMap<>();
        localAliases.put(0, 0);  // caller local 0 is a definite alias of callee param 0

        PLPolyhedron result = ExtendPL.of(
                1, 0, 0, callee,
                Collections.emptySet(),    // modifiedParams = ∅
                Collections.emptySet(),    // stackShares = ∅
                Collections.emptySet(),    // localShares = ∅ → UL fires
                Collections.emptyMap(),
                localAliases);

        Environment renv = result.getEnvironment();
        assertTrue("UL: lo0 = li0", result.satisfies(makeEq(renv, "lo0", "li0")));
        assertTrue("callee body: so0 = si0", result.satisfies(makeEq(renv, "so0", "si0")));
    }

    /**
     * Audit U4: MLA must be <em>suppressed</em> when the callee reassigns the
     * aliased parameter, even though it mutates no heap (so {@code modifiedParams}
     * is empty). The callee advances its parameter ({@code lo0 ≤ li0 − 1}, the
     * abstraction of {@code b = b.next}). The caller loaded the argument from local
     * 0, so at the call {@code si0 = li0}. The buggy MLA tie {@code Tl0 = li0} then
     * combines with the summary {@code Tl0 ≤ si0 − 1} to force {@code li0 ≤ li0 − 1}
     * — collapsing the caller relation to ⊥ and dropping a real transition.
     *
     * <p>The fix gates MLA on the summary entailing {@code lo0 = li0}; since the
     * callee changed local 0, MLA is suppressed and the caller relation stays
     * feasible. The caller's own local 0 is still preserved by UL ({@code lo0 = li0}):
     * pass-by-value means the reassignment never reaches the caller's variable.
     */
    @Test
    public void testMLA_suppressedWhenParamReassigned_avoidsBottom() throws ApronException {
        PLPolyhedron callee = buildCallee_reassignsParam();   // lo0 ≤ li0 − 1, so0 = li0

        Map<Integer, Integer> localAliases = new HashMap<>();
        localAliases.put(0, 0);  // caller local 0 is a definite alias of param 0

        PLPolyhedron result = ExtendPL.of(
                1, 0, 0, callee,
                Collections.emptySet(),    // modifiedParams = ∅ (no heap mutation)
                Collections.emptySet(),    // stackShares = ∅
                Collections.emptySet(),    // localShares = ∅ → UL fires
                Collections.emptyMap(),
                localAliases);

        Environment renv = result.getEnvironment();
        // The argument was loaded from caller local 0: si0 = li0.
        PLPolyhedron pinned = result.addConstraints(new Lincons1[]{ makeEq(renv, "si0", "li0") });
        assertFalse("U4: a reassigned-param MLA tie must not collapse the caller relation to ⊥",
                pinned.isBottom());
        // UL still preserves the caller's own local across the call (pass-by-value).
        assertTrue("UL: caller local 0 preserved (lo0 = li0)",
                result.satisfies(makeEq(renv, "lo0", "li0")));
    }

    // -----------------------------------------------------------------------
    // Precise extend — US (unchanged non-arg stack)
    // -----------------------------------------------------------------------

    /**
     * US constraint: non-arg stack element preserved when it cannot share with modified params.
     *
     * <p>Callee: void, 1 param.  Caller: lq=0, x=1, p=0, sq=2.
     * {@code stackShares = ∅} → US adds {@code so0 = si0} (non-arg stack preserved).
     */
    @Test
    public void testUS_nonArgStackPreservedWhenNoSharing() throws ApronException {
        // Callee: void, 1 param, no modification
        PLPolyhedron callee = PLPolyhedron.top(1, 0, 1, 0);

        PLPolyhedron result = ExtendPL.of(
                0, 1, 0, callee,           // lq=0, x=1, p=0
                Collections.emptySet(),    // modifiedParams = ∅
                Collections.emptySet(),    // stackShares = ∅ → US fires for si0
                Collections.emptySet(),    // localShares = ∅ (lq=0: trivial)
                Collections.emptyMap(),
                Collections.emptyMap());

        Environment renv = result.getEnvironment();
        // US: so0 = si0 (non-arg stack position 0 unchanged)
        assertTrue("US: so0 = si0", result.satisfies(makeEq(renv, "so0", "si0")));
    }

    // -----------------------------------------------------------------------
    // Helpers — callee builders
    // -----------------------------------------------------------------------

    /** Callee body in PL_{1,0 → 1,1}: {@code so0 ≤ li0 − 1}, {@code lo0 = li0}. */
    private static PLPolyhedron buildCallee_getfieldLike() throws ApronException {
        Environment env = PLPolyhedron.buildEnv(1, 0, 1, 1);
        return PLPolyhedron.of(1, 0, 1, 1, new Lincons1[]{
            new Lincons1(Lincons1.SUPEQ, new Linexpr1(env,
                new Linterm1[]{new Linterm1("li0", new MpqScalar(1)),
                               new Linterm1("so0", new MpqScalar(-1))},
                new MpqScalar(-1))),                                       // li0 − so0 − 1 ≥ 0
            makeEq(env, "lo0", "li0"),
            makeNonneg(env, "li0")
        });
    }

    /**
     * Callee that reassigns its parameter (abstraction of {@code b = b.next}) in
     * PL_{1,0 → 1,1}: {@code lo0 ≤ li0 − 1} (output local strictly shorter),
     * {@code so0 = li0} (returns the original length on the stack).
     */
    private static PLPolyhedron buildCallee_reassignsParam() throws ApronException {
        Environment env = PLPolyhedron.buildEnv(1, 0, 1, 1);
        return PLPolyhedron.of(1, 0, 1, 1, new Lincons1[]{
            new Lincons1(Lincons1.SUPEQ, new Linexpr1(env,
                new Linterm1[]{new Linterm1("li0", new MpqScalar(1)),
                               new Linterm1("lo0", new MpqScalar(-1))},
                new MpqScalar(-1))),                                       // li0 − lo0 − 1 ≥ 0
            makeEq(env, "so0", "li0"),
            makeNonneg(env, "li0"),
            makeNonneg(env, "lo0")
        });
    }

    /** Callee body in PL_{1,0 → 1,1}: {@code so0 = li0}, {@code lo0 = li0}. */
    private static PLPolyhedron buildCallee_identity() throws ApronException {
        Environment env = PLPolyhedron.buildEnv(1, 0, 1, 1);
        return PLPolyhedron.of(1, 0, 1, 1, new Lincons1[]{
            makeEq(env, "so0", "li0"),
            makeEq(env, "lo0", "li0"),
            makeNonneg(env, "li0")
        });
    }

    // -----------------------------------------------------------------------
    // Constraint factories
    // -----------------------------------------------------------------------

    private static Lincons1 makeEq(Environment env, String v1, String v2) throws ApronException {
        return new Lincons1(Lincons1.EQ,
            new Linexpr1(env,
                new Linterm1[]{new Linterm1(v1, new MpqScalar(1)),
                               new Linterm1(v2, new MpqScalar(-1))},
                new MpqScalar(0)));
    }

    private static Lincons1 makeNonneg(Environment env, String v) throws ApronException {
        return new Lincons1(Lincons1.SUPEQ,
            new Linexpr1(env, new Linterm1[]{new Linterm1(v, new MpqScalar(1))}, new MpqScalar(0)));
    }

    /** {@code c1*v1 + c2*v2 + cst ≥ 0}. */
    private static Lincons1 makeLinear(Environment env, String v1, int c1, String v2, int c2, int cst)
            throws ApronException {
        return new Lincons1(Lincons1.SUPEQ,
            new Linexpr1(env,
                new Linterm1[]{new Linterm1(v1, new MpqScalar(c1)),
                               new Linterm1(v2, new MpqScalar(c2))},
                new MpqScalar(cst)));
    }
}
