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
