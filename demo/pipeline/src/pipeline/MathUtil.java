package pipeline;

/**
 * Pure arithmetic helpers. Every method here terminates for EVERY input, so the analyser
 * reports them ALWAYS (open-world, unconditional) — the "safe" baseline of the demo.
 */
public final class MathUtil {

    private MathUtil() {}

    /**
     * Rolling polynomial checksum over the range {@code [0, n)}. When {@code n <= 0} the loop
     * runs zero times, so it terminates for every {@code int} — proved unconditional, worst
     * case {@code O(n)}.
     */
    public static long checksum(int n) {
        long acc = 0;
        for (int i = 0; i < n; i++) {
            acc = acc * 31 + i;
        }
        return acc;
    }

    /** Straight-line, branch-only, no loop: the trivial acyclic-skip termination. */
    public static int clamp(int x, int lo, int hi) {
        if (x < lo) {
            return lo;
        }
        if (x > hi) {
            return hi;
        }
        return x;
    }
}
