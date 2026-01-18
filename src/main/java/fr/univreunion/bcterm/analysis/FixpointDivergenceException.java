package fr.univreunion.bcterm.analysis;

/**
 * Thrown when a monotone-iteration analysis exhausts its iteration cap WITHOUT reaching a
 * fixpoint. The per-block states are then a truncated approximation — an under-approximation
 * for the increasing analyses (sharing, aliasing: a missed may-share pair) or an
 * over-approximation of non-cyclicity for the decreasing one (cyclicity: a spuriously
 * "acyclic" variable). Either way, using it would be unsound (it can manufacture a false
 * TERMINATES), so the affected method is marked unmodelled and its analysis aborted; the
 * existing "analysis failed → UNKNOWN" handlers in the CLP(PL)/ITS exporters turn this into
 * an honest UNKNOWN verdict.
 *
 * <p>The finite-lattice analyses converge far below the cap in practice (see
 * {@link Fixpoints#cap}); this exists as a soundness net so that no verdict ever rests on a
 * non-fixpoint, independent of the cap value.
 */
public final class FixpointDivergenceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public FixpointDivergenceException(String message) {
        super(message);
    }
}
