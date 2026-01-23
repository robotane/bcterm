package fr.univreunion.bcterm.examples;

/**
 * Fixtures for the integer-disequality guard split. Each loop terminates only
 * because its {@code !=} guard pins the variable to a single value on exit; the
 * per-transition path-length denotation cannot express a disequality (it is
 * non-convex), so before the split it was dropped — leaving a spuriously
 * non-terminating abstract ITS and an UNKNOWN verdict. The split emits the two
 * convex sign-halves ({@code x >= t+1} and {@code x <= t-1}) as separate
 * transitions, and the in-house ranker proves the two disjoint sign-regions.
 *
 * <p>Both directions of the construction are covered: {@link #signSplit} uses a
 * compare-to-zero ({@code ifne}/{@code ifeq}) while {@link #converge} uses a
 * two-operand compare ({@code if_icmpne}).
 */
public final class SignSplitLoop {

    private SignSplitLoop() {}

    /**
     * {@code |x|} decreases each step, but no single affine function does: the
     * positive branch decreases {@code x}, the negative branch increases it. The
     * loop always terminates — {@code x} moves toward 0 from whichever side it
     * starts and stops exactly there ({@code x != 0} is the only thing forbidding
     * the 0 -> 1 -> 0 oscillation the dropped guard used to admit).
     */
    public static void signSplit(int x) {
        while (x != 0) {
            if (x > 0) x = x - 1;
            else x = x + 1;
        }
    }

    /**
     * Converge to a target from either side ({@code if_icmpne} variant): {@code x}
     * walks toward {@code t} and halts on equality. Always terminates; the {@code !=}
     * guard is what bounds the walk.
     */
    public static void converge(int x, int t) {
        while (x != t) {
            if (x < t) x = x + 1;
            else x = x - 1;
        }
    }
}
