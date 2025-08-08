package fr.univreunion.bcterm.analysis.pathlength;

import fr.univreunion.bcterm.denotational.DenotationalDomain;

/**
 * {@link DenotationalDomain} instance for path-length analysis.
 *
 * <p>Spoto-Mesnard-Payet TOPLAS 2010 §6:
 * <ul>
 *   <li>⊑ — polyhedron inclusion;</li>
 *   <li>⊥ — empty polyhedron (most precise, holds no states);</li>
 *   <li>⊔ — convex hull;</li>
 *   <li>widening — Bagnara et al. 2005 ("Precise widening operators for
 *       convex polyhedra"), applied after a fixed number of iterations to
 *       force termination of the fixpoint computation.</li>
 * </ul>
 */
public final class PathLengthDomain implements DenotationalDomain<PLPolyhedron> {
    // TODO Phase 4.

    @Override
    public PLPolyhedron bottom() {
        throw new UnsupportedOperationException("Phase 4 not yet implemented");
    }

    @Override
    public boolean leq(PLPolyhedron a, PLPolyhedron b) {
        throw new UnsupportedOperationException("Phase 4 not yet implemented");
    }

    @Override
    public PLPolyhedron lub(PLPolyhedron a, PLPolyhedron b) {
        throw new UnsupportedOperationException("Phase 4 not yet implemented");
    }
}
