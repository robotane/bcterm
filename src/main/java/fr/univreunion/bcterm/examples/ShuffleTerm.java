package fr.univreunion.bcterm.examples;

/**
 * Operand-stack shuffle / negation opcode coverage fixture ({@code swap},
 * {@code dup_x1}, {@code ineg}). These used to flag a method UNSUPPORTED; they are
 * now modelled as element-level stack permutations (swap/dup_x1) and exact numeric
 * negation. Each method terminates.
 */
public final class ShuffleTerm {

    private int[] data = new int[4];

    /** {@code a[i] = a[j] = v} compiles to a {@code dup_x1} of the stored value. */
    int chainAssign(int v) {
        int r = 0;
        for (int i = 0; i < 2; i++) {
            data[i] = data[i + 1] = v;   // dup_x1: keep the value while it is stored twice
            r += data[i];
        }
        return r;
    }

    /** {@code ineg} on a down-counter; terminates. */
    int negate(int n) {
        int r = -n;                      // ineg
        while (r < 0) {
            r++;
        }
        return r;
    }
}
