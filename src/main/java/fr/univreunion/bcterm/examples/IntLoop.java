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
     * injection: pinning the rigid step with an in-loop equality presented the
     * constant as a bounded measure, admitting a spurious ranking of such (diverging) loops.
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
     * {@code idiv} with the literal {@code 2} as divisor (the top operand).
     * {@code idiv} truncates toward zero, so the floor bound {@code 2*i' <= i} is
     * unsound for a negative dividend. The ITS exporter therefore SIGN-SPLITS the
     * division block on the dividend's sign: the {@code i >= 0} region carries the
     * tight floor envelope {@code i - 1 <= 2*i' <= i} (which ranks the halving), the
     * {@code i <= -1} region the sound truncation envelope {@code i - 1 <= 2*i' <= i + 1};
     * the union is exactly {@code idiv} (sound + complete). The {@code i > 0} loop
     * guard makes only the floor region feasible, so this loop now TERMINATES via
     * RaTI. (The affine CLP/cTI path keeps the single truncation envelope and stays
     * UNKNOWN — see {@code IntLoopExportTest}.) Contrast {@link #main_count_shift}
     * ({@code ishr}, floor for all signs). Exercises {@link
     * fr.univreunion.bcterm.bytecode.DivInstruction}, {@code denotDiv}, and the
     * constant-divisor sign-split ({@code divSignSplitLocal}).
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
     * Soundness guard for {@code idiv}'s rounding: a loop that DIVERGES through a
     * <em>negative</em> dividend and must stay UNKNOWN. {@code idiv} truncates
     * toward zero, so concretely {@code (-1) / 2 == 0} and {@code i = i / 2 - 1}
     * maps {@code -1 ↦ -1}: with the guard {@code i == -1} the loop runs forever.
     * The unsound floor bound {@code 2*i' <= i} forces {@code i' <= -1} for
     * {@code i == -1}, making {@code i' = i/2 - 1 == -2 ≠ -1} so the back-edge looks
     * infeasible and the loop is falsely proved terminating (audit CE 4.1). The
     * sign-agnostic truncation envelope keeps {@code i' = 0} reachable, so the
     * divergence stays visible. {@code args.length - 1 ≥ -1} is the opaque source
     * that lets {@code i} equal {@code -1} without constant-folding the loop away.
     */
    public static void main_div_neg_diverges(String[] args) {
        int i = args.length - 1;
        while (i == -1) {
            i = i / 2 - 1;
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
