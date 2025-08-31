package fr.univreunion.bcterm.analysis.pathlength;

import java.util.ArrayList;
import java.util.List;

import apron.Abstract1;
import apron.ApronException;
import apron.Environment;
import apron.Lincons1;
import apron.Manager;
import apron.Polka;

/**
 * Path-length polyhedron {@code 𝕡𝕝_{l_i, s_i → l_o, s_o}} relating input and
 * output integer variables (one per heap variable, encoding the length of
 * the longest path of pointers reachable from it).
 *
 * <p>Def 29 of Spoto-Mesnard-Payet TOPLAS 2010, p.30:
 * <blockquote>
 *   {@code 𝕡𝕝_{l_i,s_i → l_o,s_o}} is the set of closed convex polyhedra
 *   over the variables {@code l_0^i, …, l_{n-1}^i, s_0^i, …, s_{m-1}^i,
 *   l_0^o, …, l_{n-1}^o, s_0^o, …, s_{m'-1}^o} built from constraints of
 *   the form {@code α_1 v_1 + … + α_k v_k ≤ β}.
 * </blockquote>
 *
 * <p>Variable naming convention:
 * <ul>
 *   <li>{@code "li" + k} — input local k ({@code l_k^i}, 0 ≤ k < li)</li>
 *   <li>{@code "si" + k} — input stack k ({@code s_k^i}, 0 ≤ k < si)</li>
 *   <li>{@code "lo" + k} — output local k ({@code l_k^o}, 0 ≤ k < lo)</li>
 *   <li>{@code "so" + k} — output stack k ({@code s_k^o}, 0 ≤ k < so)</li>
 * </ul>
 * Temporaries used in {@link #seqCompose}: {@code "tl" + k}, {@code "ts" + k}.
 *
 * <p>Backed by Apron's {@code Polka(false)} (loose polyhedra). Widening uses
 * Bagnara et al. 2005 (Apron's built-in {@code widening}).
 */
public final class PLPolyhedron {

    /** Package-private Polka manager shared by all instances. */
    static final Manager MGR = new Polka(false);

    final int li;  // input locals count
    final int si;  // input stack count
    final int lo;  // output locals count
    final int so;  // output stack count
    final Abstract1 abs;

    PLPolyhedron(int li, int si, int lo, int so, Abstract1 abs) {
        this.li = li; this.si = si; this.lo = lo; this.so = so; this.abs = abs;
    }

    // =========================================================================
    // Static factories
    // =========================================================================

    /** Universe (⊤ = no constraints — most imprecise). */
    public static PLPolyhedron top(int li, int si, int lo, int so) {
        try {
            return new PLPolyhedron(li, si, lo, so,
                    new Abstract1(MGR, buildEnv(li, si, lo, so)));
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Empty (⊥ = contradictory constraints — most precise, bottom of lattice). */
    public static PLPolyhedron bottom(int li, int si, int lo, int so) {
        try {
            return new PLPolyhedron(li, si, lo, so,
                    new Abstract1(MGR, buildEnv(li, si, lo, so), true));
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Constructs a polyhedron from an explicit constraint set; universe ∧ cs. */
    public static PLPolyhedron of(int li, int si, int lo, int so, Lincons1[] cs) {
        try {
            Environment env = buildEnv(li, si, lo, so);
            Abstract1 abs = new Abstract1(MGR, env);
            abs = abs.meetCopy(MGR, cs);
            return new PLPolyhedron(li, si, lo, so, abs);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Lattice operations (Def 35 ordering/join, Def 51 widening)
    // =========================================================================

    /** ⊑: polyhedron inclusion (this ⊑ other). */
    public boolean leq(PLPolyhedron other) {
        try { return abs.isIncluded(MGR, other.abs); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** ⊔: convex hull (join). */
    public PLPolyhedron join(PLPolyhedron other) {
        try { return new PLPolyhedron(li, si, lo, so, abs.joinCopy(MGR, other.abs)); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** ⊓: intersection (meet). */
    public PLPolyhedron meet(PLPolyhedron other) {
        try { return new PLPolyhedron(li, si, lo, so, abs.meetCopy(MGR, other.abs)); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Widening: {@code this ∇ other}, assuming {@code this ⊑ other}.
     * Uses Bagnara et al. 2005 widening (Apron built-in).
     */
    public PLPolyhedron widen(PLPolyhedron other) {
        try { return new PLPolyhedron(li, si, lo, so, abs.widening(MGR, other.abs)); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Returns {@code true} iff this polyhedron is empty (⊥). */
    public boolean isBottom() {
        try { return abs.isBottom(MGR); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Returns {@code true} iff this polyhedron is the universe (⊤). */
    public boolean isTop() {
        try { return abs.isTop(MGR); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Constraint manipulation
    // =========================================================================

    /** Returns a new polyhedron with the given additional constraints (meet). */
    public PLPolyhedron addConstraints(Lincons1[] cs) {
        try { return new PLPolyhedron(li, si, lo, so, abs.meetCopy(MGR, cs)); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Tests whether all points in this polyhedron satisfy the given constraint.
     * Useful for unit tests.
     */
    public boolean satisfies(Lincons1 c) {
        try { return abs.satisfy(MGR, c); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Sequential composition (;^PL, p.33 of TOPLAS 2010)
    // =========================================================================

    /**
     * Sequential composition {@code this ;^PL other}.
     *
     * <p>Requires {@code this.lo == other.li} and {@code this.so == other.si}.
     * The intermediate variables (output of {@code this} = input of {@code other})
     * are renamed to temporaries {@code tl_k} / {@code ts_k}, the two polyhedra
     * are extended to the joint environment, met, and the temporaries are
     * projected out.
     *
     * @return polyhedron over {@code (li, si) → (other.lo, other.so)}
     */
    public PLPolyhedron seqCompose(PLPolyhedron other) {
        // Step 1: rename this's output lo_k/so_k → tl_k/ts_k
        String[] thisOutFrom = new String[lo + so];
        String[] thisOutTo   = new String[lo + so];
        for (int k = 0; k < lo; k++) { thisOutFrom[k]    = "lo" + k; thisOutTo[k]    = "tl" + k; }
        for (int k = 0; k < so; k++) { thisOutFrom[lo+k] = "so" + k; thisOutTo[lo+k] = "ts" + k; }

        // Step 2: rename other's input li_k/si_k → tl_k/ts_k
        String[] otherInFrom = new String[other.li + other.si];
        String[] otherInTo   = new String[other.li + other.si];
        for (int k = 0; k < other.li; k++) { otherInFrom[k]         = "li" + k; otherInTo[k]         = "tl" + k; }
        for (int k = 0; k < other.si; k++) { otherInFrom[other.li+k] = "si" + k; otherInTo[other.li+k] = "ts" + k; }

        try {
            Abstract1 a1 = thisOutFrom.length > 0
                    ? abs.renameCopy(MGR, thisOutFrom, thisOutTo) : abs;
            Abstract1 a2 = otherInFrom.length > 0
                    ? other.abs.renameCopy(MGR, otherInFrom, otherInTo) : other.abs;

            // Build joint environment: {li*, si*, tl*, ts*, lo*, so*}
            List<String> jointVars = new ArrayList<String>();
            for (int k = 0; k < li;       k++) jointVars.add("li" + k);
            for (int k = 0; k < si;       k++) jointVars.add("si" + k);
            for (int k = 0; k < lo;       k++) jointVars.add("tl" + k);  // lo == other.li
            for (int k = 0; k < so;       k++) jointVars.add("ts" + k);  // so == other.si
            for (int k = 0; k < other.lo; k++) jointVars.add("lo" + k);
            for (int k = 0; k < other.so; k++) jointVars.add("so" + k);
            Environment jointEnv = new Environment(new String[0],
                    jointVars.toArray(new String[0]));

            Abstract1 a1j = a1.changeEnvironmentCopy(MGR, jointEnv, false);
            Abstract1 a2j = a2.changeEnvironmentCopy(MGR, jointEnv, false);
            Abstract1 met = a1j.meetCopy(MGR, a2j);

            // Project away temporaries by switching to result environment
            Environment resultEnv = buildEnv(li, si, other.lo, other.so);
            Abstract1 result = met.changeEnvironmentCopy(MGR, resultEnv, true);

            return new PLPolyhedron(li, si, other.lo, other.so, result);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Dimension accessors
    // =========================================================================

    /** Returns the linear constraints of this polyhedron (for CLP(PL) export). */
    public Lincons1[] toLincons() {
        try { return abs.toLincons(MGR); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    public int getLi() { return li; }
    public int getSi() { return si; }
    public int getLo() { return lo; }
    public int getSo() { return so; }
    public Abstract1 getAbs() { return abs; }
    public Environment getEnvironment() { return abs.getEnvironment(); }

    // =========================================================================
    // Helpers — variable naming and environment construction
    // =========================================================================

    /** Input local k: {@code "li" + k}. */
    static String li(int k) { return "li" + k; }
    /** Input stack k: {@code "si" + k}. */
    static String si(int k) { return "si" + k; }
    /** Output local k: {@code "lo" + k}. */
    static String lo(int k) { return "lo" + k; }
    /** Output stack k: {@code "so" + k}. */
    static String so(int k) { return "so" + k; }

    static Environment buildEnv(int li, int si, int lo, int so) throws ApronException {
        List<String> vars = new ArrayList<String>();
        for (int k = 0; k < li; k++) vars.add("li" + k);
        for (int k = 0; k < si; k++) vars.add("si" + k);
        for (int k = 0; k < lo; k++) vars.add("lo" + k);
        for (int k = 0; k < so; k++) vars.add("so" + k);
        return new Environment(new String[0], vars.toArray(new String[0]));
    }

    // =========================================================================
    // Object methods
    // =========================================================================

    @Override
    public String toString() {
        try { return abs.toString(MGR); }
        catch (Exception e) { return abs.toString(); }
    }
}
