package fr.univreunion.bcterm.examples;

/**
 * Loop shapes exercising the path-length exactness classification
 * ({@code TransitionExactness}) that underlies the non-termination realizability
 * check. The classifier decides, per block relation, whether the abstraction is
 * tight (EXACT) or an over-approximation (LOSSY) — only an all-EXACT recurrent
 * witness lifts to a sound program-level non-termination proof.
 *
 * <p>None of these are analysed for a verdict here; the fixture exists so a unit
 * test can assert the structural classification on real bytecode.
 */
public class NonTermShapes {

    /** Instance integer field, read in a guard below (a free integer to the abstraction). */
    private int g;

    /**
     * Stationary no-progress loop: an empty body behind an integer guard that never
     * changes {@code i}. Every block relation is data movement + an exact guard, so
     * the whole method is EXACT. (Diverges when called with {@code i == 0}.)
     */
    public static void stuck(int i) {
        while (i == 0) {
            // no progress
        }
    }

    /**
     * Exact down-counter: {@code iinc}/{@code if_icmp}/{@code iload} only, all EXACT.
     * (Terminating — EXACT but NOT stationary; the realizability check needs both.)
     */
    public static void down(int i) {
        while (i > 0) {
            i--;
        }
    }

    /**
     * Guard reads a primitive instance field ({@code getfield g}), which the
     * path-length abstraction leaves a free integer — the block relation is LOSSY,
     * so this loop can never be certified non-terminating by the realizability check
     * (honest: the abstraction cannot know the field stays positive).
     */
    public void fieldLoop() {
        while (this.g > 0) {
            // no progress
        }
    }
}
