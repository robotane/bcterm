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
     * <p>This loop is intentionally <em>not</em> ranked: cTI needs {@code step ≥ 1}
     * inside the loop predicate, but {@code step}'s constant value is lost once it
     * becomes a free loop-predicate argument. Recovering it soundly needs argument
     * specialisation that drops the constant argument — merely pinning it with an
     * in-loop equality is unsound (cTI then mistakes the rigid constant for a
     * bounded measure and falsely ranks even diverging loops; see
     * {@code main_count_sub_neg}). Unlike {@code iinc}, whose decrement constant
     * lives inside the instruction, {@code isub} takes its step from the stack.
     */
    public static void main_count_sub(String[] args) {
        int step = 1;
        int sum = 0;
        for (int i = 10; i > 0; i = i - step) {
            sum = sum + i;
        }
    }

    /**
     * Soundness guard: a diverging increasing integer loop. With a <em>negative</em>
     * constant step, {@code i = i - step} is {@code i = i + 1}: {@code i} grows, the
     * {@code i > 0} test never fails, so the loop <strong>diverges</strong> and must
     * stay UNKNOWN. It pins that we never reintroduce the unsound constant-argument
     * injection: pinning the rigid step with an in-loop equality made cTI mistake
     * the constant for a bounded measure and falsely prove such loops terminating.
     */
    public static void main_count_sub_neg(String[] args) {
        int step = -1;
        int sum = 0;
        for (int i = 10; i > 0; i = i - step) {
            sum = sum + i;
        }
    }
}
