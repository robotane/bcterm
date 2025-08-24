package fr.univreunion.bcterm.analysis.pathlength;

import fr.univreunion.bcterm.denotational.DenotationalDomain;

/**
 * {@link DenotationalDomain} instance for path-length analysis.
 *
 * <p>Spoto-Mesnard-Payet TOPLAS 2010 §6 (Def 35 / Def 51):
 * <ul>
 *   <li>⊑ — polyhedron inclusion (smaller = more constraints = more precise);</li>
 *   <li>⊥ — empty polyhedron over the frame dimensions (most precise);</li>
 *   <li>⊔ — convex hull;</li>
 *   <li>widening — Bagnara et al. 2005 (Apron built-in), applied after a fixed
 *       number of iterations to force termination of the fixpoint computation.</li>
 * </ul>
 *
 * <p>The domain is parameterised by the frame dimensions (li, si, lo, so) of the
 * method being analysed. The fixpoint iterator (not yet wired) creates a single
 * {@code PathLengthDomain} instance per method scope.
 */
public final class PathLengthDomain implements DenotationalDomain<PLPolyhedron> {

    private final int li;
    private final int si;
    private final int lo;
    private final int so;

    /**
     * Creates a domain instance for a method with the given frame dimensions.
     *
     * @param li input locals count
     * @param si input stack count
     * @param lo output locals count
     * @param so output stack count
     */
    public PathLengthDomain(int li, int si, int lo, int so) {
        this.li = li; this.si = si; this.lo = lo; this.so = so;
    }

    /** ⊥ = empty polyhedron (most precise; no state is represented). */
    @Override
    public PLPolyhedron bottom() {
        return PLPolyhedron.bottom(li, si, lo, so);
    }

    /** ⊑ = polyhedron inclusion: {@code a ⊑ b} iff {@code a ⊆ b}. */
    @Override
    public boolean leq(PLPolyhedron a, PLPolyhedron b) {
        return a.leq(b);
    }

    /** ⊔ = convex hull of two polyhedra. */
    @Override
    public PLPolyhedron lub(PLPolyhedron a, PLPolyhedron b) {
        return a.join(b);
    }

    /**
     * Widening: {@code a ∇ b}, assuming {@code a ⊑ b}.
     * Used by the fixpoint iterator to force convergence.
     */
    public PLPolyhedron widen(PLPolyhedron a, PLPolyhedron b) {
        return a.widen(b);
    }
}
