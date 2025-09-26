package fr.univreunion.bcterm.examples;

/**
 * Integer-counter loops — exercise the {@code iinc} update (Def 37
 * {@code lo_i = li_i + c}). Without {@code iinc} wired in the importer the
 * counter was modelled as constant, so these loops could not be ranked.
 */
public class IntLoop {

    /** Up-counter: {@code for (i = 0; i < n; i++)} — iinc(i, +1). */
    public static void main_count_up(String[] args) {
        int n = 10;
        int sum = 0;
        for (int i = 0; i < n; i++) {
            sum = sum + i;
        }
    }

    /** Down-counter: {@code for (i = n; i > 0; i--)} — iinc(i, -1). */
    public static void main_count_down(String[] args) {
        int sum = 0;
        for (int i = 10; i > 0; i--) {
            sum = sum + i;
        }
    }

    /**
     * Down-counter using real subtraction: {@code i = i - step}. Subtracting a
     * <em>local</em> ({@code step}) — not a literal — forces javac to emit
     * {@code isub} (a literal {@code i - 1} would fold to {@code iinc}).
     * Exercises {@link fr.univreunion.bcterm.bytecode.SubInstruction} and
     * {@code denotSub}, which models it exactly as {@code i' = i - step}.
     *
     * <p>This loop is <em>not</em> ranked yet: cTI needs {@code step ≥ 1} inside
     * the loop predicate, but {@code step}'s constant value is known only at the
     * loop entry and lost once {@code step} becomes a free loop-predicate
     * argument. Ranking it needs loop-invariant / constant propagation — see
     * {@code IntLoopExportTest.subModeledAsDifference}. Unlike {@code iinc}, whose
     * decrement constant lives inside the instruction, {@code isub} takes its step
     * from the stack.
     */
    public static void main_count_sub(String[] args) {
        int step = 1;
        int sum = 0;
        for (int i = 10; i > 0; i = i - step) {
            sum = sum + i;
        }
    }
}
