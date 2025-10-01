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
     * {@code denotSub}, which models it exactly as {@code i' = i - step}. It
     * TERMINATES: the constant {@code step} is recovered by constant-folding the
     * {@code iload step} into {@code iconst 1}, baking the decrement into the
     * relation coefficient ({@code i' = i - 1}, like {@code iinc}) without pinning
     * {@code step} as a rigid argument. A runtime (non-constant) step would
     * correctly stay UNKNOWN.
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

    /**
     * Geometric down-counter using integer division: {@code i = i / 2}. javac emits
     * {@code idiv} with the literal {@code 2} as divisor (the top operand). {@code
     * denotDiv} recovers the linear bound {@code 2*i' <= i <= 2*i' + 1}; with the
     * {@code i > 0} guard this is a well-founded decrease ({@code i} at least halves
     * each step), so cTI ranks it. Exercises {@link
     * fr.univreunion.bcterm.bytecode.DivInstruction} and the constant-divisor case
     * of {@code denotDiv}.
     */
    public static void main_count_div(String[] args) {
        int sum = 0;
        for (int i = 100; i > 0; i = i / 2) {
            sum = sum + i;
        }
    }

    /**
     * Geometric down-counter using an arithmetic right shift: {@code i >>= 1}.
     * {@code ishr} by the constant {@code 1} is floor-division by {@code 2}, so
     * {@code denotDiv} (via {@code 2^k}) gives {@code 2*i' <= i <= 2*i' + 1}; with
     * the {@code i > 0} guard this is a well-founded decrease. Exercises {@link
     * fr.univreunion.bcterm.bytecode.ShrInstruction}.
     */
    public static void main_count_shift(String[] args) {
        int sum = 0;
        for (int i = 100; i > 0; i = i >> 1) {
            sum = sum + i;
        }
    }

    /**
     * Stack-balance guard for the opaque binary ops {@code rem}/{@code and}/
     * {@code or}/{@code xor}/{@code ushr}. Each pops two ints and pushes one; an
     * unmodelled one would leave a stray operand on the abstract stack and could
     * derail the type-analysis fixpoint (the same class of bug an unhandled branch
     * once caused). This just needs to import and export without hanging.
     */
    public static void main_bitops(String[] args) {
        int a = 17, b = 5;
        int x = (a % 3) | (b & 6);
        int y = x ^ (b >>> 1);
        int sum = x + y;
    }
}
