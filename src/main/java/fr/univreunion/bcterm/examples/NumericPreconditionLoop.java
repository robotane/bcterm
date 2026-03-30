package fr.univreunion.bcterm.examples;

/**
 * Fixtures for the closed-world <em>numeric</em> precondition (Plan A). The loop
 * {@code while (i < n) i += step} terminates only for a positive {@code step}: with
 * {@code step <= 0} the counter never reaches {@code n}, so it diverges for real (no integer
 * wraparound rescues it — unlike a {@code while(n!=0)n--} countdown, which two's-complement
 * arithmetic makes terminate for every {@code int}). Open-world the loop is therefore honestly
 * unprovable; whether it terminates depends entirely on the {@code step} its callers pass.
 *
 * <p>{@link #stride} is only ever called with a positive {@code step}, so the convex hull of
 * its call-site inputs ({@code step >= 1}) is a precondition under which it ranks — a
 * closed-world TERMINATES. {@link #strideBad} has the same body but a caller passing
 * {@code step = 0}, so its hull admits a diverging value; it must NOT be discharged. The two
 * share a body so the only difference the analysis can act on is the call-site precondition.
 */
public final class NumericPreconditionLoop {

    private NumericPreconditionLoop() {}

    /** Terminates iff {@code step >= 1}; here entered only with a positive step. */
    static void stride(int i, int n, int step) {
        while (i < n) {
            i = i + step;
        }
    }

    /** Same body as {@link #stride}, but a caller passes a non-positive step. */
    static void strideBad(int i, int n, int step) {
        while (i < n) {
            i = i + step;
        }
    }

    /** Sole caller of {@link #stride}: every site passes a positive step. */
    public static void runGood() {
        stride(0, 100, 1);
        stride(0, 50, 2);
    }

    /** Sole caller of {@link #strideBad}: passes a diverging {@code step = 0}. */
    public static void runBad() {
        strideBad(0, 100, 0);
    }
}
