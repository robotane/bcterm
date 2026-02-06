package fr.univreunion.bcterm.examples;

/**
 * Integer instance field used as a loop counter (B-field family, mirrors
 * costa09-example_3 and costa09-example_5). The loop counter is the field
 * {@code i}, read with {@code getfield} and written with {@code putfield}; the
 * abstraction must track that field's integer value as a state dimension (a ghost
 * local) to rank these loops, and must REFUSE to do so when the field can be
 * written through an aliasing reference (the {@link #aliasedCancel} barrier).
 */
public class FieldCounter {

    int i;

    /**
     * Up-counter on {@code this.i}, no aliasing — terminates once the field is
     * tracked. The only access to field {@code i} is through {@code this}, so the
     * alias gate promotes it to a ghost local and {@code while (i < n) i++} ranks
     * by {@code n - i}.
     */
    public void incToN(int n) {
        while (i < n) {
            i++;
        }
    }

    /** Down-counter on {@code this.i} — terminates (ranks by {@code i}). */
    public void decToZero() {
        while (i > 0) {
            i--;
        }
    }

    /**
     * Soundness barrier (mirrors costa09-example_5 {@code Loops3.m}): a second
     * reference {@code x} may alias {@code this} and decrements the SAME field,
     * cancelling the increment. If {@code x == this} the loop diverges, so this must
     * stay UNKNOWN — the field-promotion alias gate must refuse to track {@code this.i}
     * because field {@code i} is also written through {@code x} (not provably {@code this}).
     */
    public void aliasedCancel(int n, FieldCounter x) {
        while (i < n) {
            i++;
            x.i--;
        }
    }
}
