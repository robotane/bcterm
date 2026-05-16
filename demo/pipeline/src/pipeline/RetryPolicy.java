package pipeline;

/**
 * Exponential-style backoff bookkeeping. The interesting method, {@link #backoff}, only
 * terminates when the step is positive.
 */
public final class RetryPolicy {

    private final int maxDelay;

    public RetryPolicy(int maxDelay) {
        this.maxDelay = maxDelay;
    }

    /**
     * Burns down {@code remaining} budget by {@code step} each round.
     *
     * <p>LATENT BUG / MISSING GUARD: for {@code step <= 0} the budget never decreases and the
     * loop diverges. There is no defensive check here, so open-world the method is UNKNOWN.
     * Every call site in {@link Pipeline} passes a positive constant step, so the convex hull
     * of the actual call sites ({@code step >= 1}) is a NUMERIC precondition under which the
     * loop ranks — the analyser reports it CLOSED_WORLD ("terminates as called in this
     * program, bounded by callers"). That report line is exactly the implicit contract a reviewer must
     * turn into a real guard before {@code backoff} is exposed.
     */
    public int backoff(int remaining, int step) {
        int rounds = 0;
        while (remaining > 0) {
            remaining = remaining - step;
            rounds = rounds + 1;
        }
        return rounds;
    }
}
