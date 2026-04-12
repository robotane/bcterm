package pipeline;

/**
 * Decides how many rounds a seed job needs to "settle". The settling rule is a hailstone
 * (Collatz) iteration whose termination for all seeds is an open mathematical problem.
 */
public final class Scheduler {

    private Scheduler() {}

    /**
     * Hailstone / Collatz iteration. Whether it terminates for every {@code n} is unknown to
     * mathematics, so no ranking function exists and the analyser honestly reports MIGHT_NOT
     * (its own loop) — it never fabricates a bound nor a divergence witness.
     */
    static int settleRounds(int n) {
        int rounds = 0;
        while (n > 1) {
            if ((n & 1) == 0) {
                n = n / 2;
            } else {
                n = 3 * n + 1;
            }
            rounds = rounds + 1;
        }
        return rounds;
    }

    /**
     * No loop of its own, but forwards a symbolic seed to {@link #settleRounds} (which the
     * numeric tier cannot bound either), so it inherits the doubt — reported as
     * "calls settleRounds, which might not terminate".
     */
    static int schedule(int seed) {
        return settleRounds(seed) + 1;
    }
}
