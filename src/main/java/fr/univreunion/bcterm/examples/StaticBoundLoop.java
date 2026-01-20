package fr.univreunion.bcterm.examples;

/**
 * Loop bound carried by a static int field. A {@code getstatic} of an int has no
 * path length, so it was modelled as a FRESH free value on every read — losing the
 * loop-invariant bound and making {@code i < BOUND} a nondeterministic branch with
 * no decreasing measure (RaTI: UNKNOWN, sound but imprecise). When {@code BOUND} is
 * provably not written inside the loop (nor by any in-program callee), it is a
 * loop-invariant and the loop is rankable by {@code BOUND - i}.
 *
 * <p>{@link #bounded} must become provable; {@link #mutatingBound} mutates the field
 * inside the loop and genuinely diverges, so it must STAY UNKNOWN — the soundness
 * gate (treat the static as invariant only when it is not written in the method) is
 * what keeps the two apart.
 */
public final class StaticBoundLoop {

    static int BOUND = 1000;

    /** Counter loop whose ceiling is an unmutated static field — must be provable. */
    int bounded() {
        int s = 0;
        for (int i = 0; i < BOUND; i++) {
            s += i;
        }
        return s;
    }

    /** The static ceiling is incremented every iteration — diverges, must stay UNKNOWN. */
    void mutatingBound() {
        int i = 0;
        while (i < BOUND) {
            i++;
            BOUND++;          // races the counter forever: NOT terminating
        }
    }
}
