package fr.univreunion.bcterm.examples;

/**
 * Numeric (integer) termination patterns that exercise ranking power
 * <em>beyond</em> a single affine level mapping — nested loops
 * (lexicographic), phase-change loops (multiphase), and constant-bounded
 * increasing counters. These are the everyday shapes of real imperative code,
 * under-represented in the heap-centric paper corpus, and are where the
 * lexicographic / multiphase ranking engines (RaTI, iRankFinder) prove
 * termination that a single affine level mapping leaves open.
 *
 * <p>All loops here genuinely terminate; the diverging guard lives in
 * {@link IntLoop#main_count_sub_neg}.
 */
public class NumericLoops {

    /**
     * Doubly-nested counted loop {@code for i<n { for j<m {} }}. The inner counter
     * resets every outer iteration, so no single affine function decreases on every
     * step — a <em>lexicographic</em> ranking {@code (n-i, m-j)} is needed. A single
     * affine level mapping cannot express it; the ranking engines (RaTI / iRankFinder)
     * synthesise the pair.
     */
    public static void nested(int n, int m) {
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < m; j++) {
                // body
            }
        }
    }

    /**
     * Multiphase loop: first drain {@code x} to 0, then drain {@code y}. Neither
     * {@code x} nor {@code y} decreases throughout — the measure changes phase when
     * {@code x} hits 0. iRankFinder's multiphase ranking handles it; a single affine
     * function does not.
     */
    public static void multiphase(int x, int y) {
        while (x > 0 || y > 0) {
            if (x > 0) {
                x = x - 1;
            } else {
                y = y - 1;
            }
        }
    }

    /**
     * Constant-bounded <em>increasing</em> counter with a non-unit step
     * ({@code i += 3; i < 100}). The same shape as {@code Exc.main}: an increasing
     * counter against a literal bound, ranked by the ranking engines (RaTI /
     * iRankFinder) with the rank {@code (100 - i)}.
     */
    public static void boundedUp(String[] args) {
        for (int i = 0; i < 100; i += 3) {
            // body
        }
    }

    /**
     * Two-variable single loop where the ranking measure is {@code n - i} with a
     * variable bound and a step of 2 ({@code i += 2; i < n}). Increasing counter
     * against a <em>parametric</em> bound — again iRankFinder's territory.
     */
    public static void upToParam(int n) {
        int i = 0;
        while (i < n) {
            i = i + 2;
        }
    }

    /**
     * Sequential (not nested) phase loops sharing no measure: count {@code a} down,
     * then count {@code b} down. The second loop's progress is unrelated to the
     * first; a lexicographic / multiphase argument proves the whole method.
     */
    public static void sequential(int a, int b) {
        while (a > 0) {
            a = a - 1;
        }
        while (b > 0) {
            b = b - 1;
        }
    }
}
