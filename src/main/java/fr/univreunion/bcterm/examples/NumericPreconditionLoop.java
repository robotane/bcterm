package fr.univreunion.bcterm.examples;

/**
 * Fixtures for the closed-world <em>numeric</em> precondition (Plan A). The loop
 * {@code while (n != 0) n--} terminates only for {@code n >= 0}: for a negative {@code n}
 * the {@code != 0} guard never fires (it decreases away from zero), so open-world the loop
 * is honestly unprovable. Whether it terminates therefore depends entirely on the values its
 * in-program callers pass.
 *
 * <p>{@link #countdownPos} is only ever called with non-negative constants, so the convex
 * hull of its call-site inputs ({@code 5 <= n <= 10}) is a precondition under which the loop
 * ranks — a closed-world TERMINATES. {@link #countdownNeg} has the same body but a caller
 * passing {@code -1}, so its hull includes a value on which the loop diverges; it must NOT be
 * discharged. The two share a body so the only difference the analysis can act on is the
 * call-site numeric precondition.
 */
public final class NumericPreconditionLoop {

    private NumericPreconditionLoop() {}

    /** Terminates iff {@code n >= 0}; here entered only with non-negative constants. */
    static void countdownPos(int n) {
        while (n != 0) {
            n = n - 1;
        }
    }

    /** Same body as {@link #countdownPos}, but a caller passes a negative actual. */
    static void countdownNeg(int n) {
        while (n != 0) {
            n = n - 1;
        }
    }

    /** Sole caller of {@link #countdownPos}: every site passes {@code n >= 0}. */
    public static void runPos() {
        countdownPos(5);
        countdownPos(10);
    }

    /** Sole caller of {@link #countdownNeg}: passes a diverging {@code -1}. */
    public static void runNeg() {
        countdownNeg(-1);
    }
}
