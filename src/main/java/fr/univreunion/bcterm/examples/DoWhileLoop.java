package fr.univreunion.bcterm.examples;

/**
 * Bottom-test ({@code do}/{@code while}) loops — the loop guard sits at the
 * <em>end</em> of the body, so javac makes the body block the branch target and
 * the whole method can start directly with it. These exercise
 * {@code CfgBuilder.normalizePrefixedJoins}, which lifts the conditional prefix
 * off such a join and re-emits it on the back edge only.
 *
 * <p>They used to be lost entirely: the old normalisation left a stale duplicate
 * of the join in the block list (a second block with the same id, edgeless), and
 * a bare do-while whose body is the entry block was never normalised at all — its
 * prefix popped an empty operand stack at method entry, so every do-while failed
 * with {@code IllegalArgumentException: no such variable} → UNKNOWN. See
 * {@code MergeBalanceTest} (stack balance) and {@code DoWhileNormalizationTest}.
 */
public class DoWhileLoop {

    /** Plain bottom-test loop with a statement before it. TERMINATES. */
    public static void plain(int x) {
        int sink = x;
        do {
            x--;
        } while (x > 0);
    }

    /** Bare do-while: the body IS the method-entry block (no preamble). TERMINATES. */
    public static void bare(int x) {
        do {
            x--;
        } while (x > 0);
    }

    /** Bottom-test loop with an inner {@code if} at the top of the body. TERMINATES. */
    public static void innerIf(int x) {
        do {
            if (x <= 0) {
                x = 0;
            }
            x--;
        } while (x > 0);
    }

    /**
     * Do-while whose body sits behind a possibly-throwing statement (the division
     * has an exceptional edge to the catch). The loop-entry edge from the try body
     * must NOT assert the loop guard — doing so would cut states and could prove a
     * divergent variant terminating. TERMINATES.
     */
    public static void guarded(int x) {
        int sink = 10;
        try {
            sink = 10 / x;
            do {
                x--;
            } while (x > 0);
        } catch (ArithmeticException e) {
            // swallow
        }
    }
}
