package fr.univreunion.bcterm.analysis;

import fr.univreunion.bcterm.program.Method;

/**
 * Shared policy for the bounded-lattice chaotic-iteration fixpoints (sharing, cyclicity,
 * aliasing). Each iterates a monotone transfer over a FINITE lattice, so it converges in a
 * number of rounds bounded by the lattice height; {@link #cap} is a generous, size-aware
 * safety bound they reach far below in practice. Should a pathological method ever exhaust
 * it, {@link #diverged} refuses the truncated (non-fixpoint) result rather than emit a
 * verdict from it — the only sound response (see {@link FixpointDivergenceException}).
 */
public final class Fixpoints {

    private Fixpoints() {
    }

    /**
     * Generous, size-aware iteration cap for a chaotic iteration visiting all {@code blocks}
     * blocks each round. Scales with the method so larger CFGs still converge to a real
     * fixpoint; the constant floor covers tiny methods.
     */
    public static int cap(int blocks) {
        return Math.max(64, blocks * 8);
    }

    /**
     * Mark {@code method} unmodelled (→ UNKNOWN) and build the exception that aborts its
     * analysis. Returned (not thrown) so the call site reads {@code throw diverged(...)},
     * keeping the control flow explicit.
     */
    public static FixpointDivergenceException diverged(Method method, String analysis, int cap) {
        String reason = analysis + " fixpoint did not converge within " + cap + " iterations";
        method.markUnsupported(reason);
        return new FixpointDivergenceException(reason);
    }
}
