package fr.univreunion.bcterm.examples;

/**
 * Category-2 (long/double/float) opcode coverage fixture. Before these were
 * modelled, any method touching a {@code long}/{@code double} constant
 * ({@code lconst}/{@code dconst}), a numeric conversion ({@code i2l}/{@code l2d}/
 * {@code d2i}), or a wide comparison ({@code lcmp}/{@code dcmpg}) was flagged
 * UNSUPPORTED. Each category-2 value is one abstract stack element, like every
 * other value in the path-length model.
 */
public final class NumericTerm {

    /** Long down-counter: {@code lconst_1} + {@code lsub} + {@code lcmp}; terminates. */
    long countdown(long n) {
        while (n > 0) {  // lconst_0 ; lcmp ; ifle
            n--;         // lconst_1 ; lsub
        }
        return n;
    }

    /**
     * Soundness counter-example (audit U2, CE 4.2). The loop body adds {@code 1e9}
     * to {@code j} every iteration ({@code j - (-1e9f)}), so for any {@code j > 0}
     * it <em>diverges</em>. It must NOT be proved terminating. The old model made it
     * a false TERMINATES three ways: the float literal {@code -1e9f} was pinned to a
     * fixed value, {@code fsub} was modelled as exact integer subtraction, and
     * {@code f2i} as the identity — together abstracting the body to {@code j' = j - c}
     * (a decrease). With floats free, fp arithmetic opaque and {@code f2i} opaque,
     * {@code j'} is free → no spurious ranking.
     */
    int divergeViaFloat(int j) {
        while (j > 0) {                 // ifle
            j = (int) (j - (-1.0e9f));  // i2f ; fsub ; f2i
        }
        return j;
    }

    /** Mixes conversions (i2l, l2d, d2i) and a double comparison (dcmpg). */
    int scale(int k) {
        long w = k;        // i2l
        double d = w * 2;  // l2d
        if (d > 1000.0) {  // dcmpg
            d = 1000.0;
        }
        return (int) d;    // d2i
    }
}
