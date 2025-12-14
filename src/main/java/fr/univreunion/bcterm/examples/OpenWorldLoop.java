package fr.univreunion.bcterm.examples;

/**
 * Soundness fixture for audit A1 / S1 — an unanalysable in-program callee must be
 * modelled as possibly diverging, not as a terminating sink. {@link #caller} runs a
 * bounded down-counter loop that calls {@link #helper} each iteration. If
 * {@code helper} is analysable (it is — empty, terminates), {@code caller}
 * TERMINATES. If {@code helper} cannot be analysed (an unmodelled opcode or a failed
 * import marks it {@code unsupported}), BCTerm cannot prove it terminates, so a call
 * to it inside the loop must keep {@code caller} UNKNOWN — otherwise a diverging
 * helper would let the bounded loop be wrongly proved terminating.
 */
public final class OpenWorldLoop {

    /** Analysable, terminating helper. */
    static void helper(int x) {
    }

    /** Bounded loop calling the helper each iteration. */
    static void caller(int n) {
        int i = n;
        while (i > 0) {
            helper(i);
            i--;
        }
    }
}
