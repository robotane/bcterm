package fr.univreunion.bcterm.examples;

/**
 * Audit residual: straight-line operand-stack balance for the two
 * width/pairing cases that {@code MergeBalanceTest} (merge points only) cannot see.
 *
 * <ul>
 *   <li>{@link #discardNewObject()} — an explicit {@code new Object()} compiles to
 *       {@code new/dup/invokespecial Object.<init>/pop}. The {@code Object.<init>} is NOT
 *       the {@code aload_0} super() form, so the block-builder peephole does not cancel it;
 *       it must pop its receiver. Modelled as a no-op skip it left a phantom reference
 *       (exit depth 1 instead of 0).</li>
 *   <li>{@link #discardLong()} — a discarded {@code long} result compiles to
 *       {@code invokestatic ...()J; pop2}. The {@code pop2} acts on ONE category-2 value
 *       (one element in the abstract stack), so it must drop one element, not two. A fixed
 *       two-slot pop under-flowed the stack (exit depth below 0).</li>
 * </ul>
 *
 * Both methods are void and straight-line, so a correct model leaves every block at exit
 * depth 0; {@code StackBalanceTest} asserts exactly that.
 */
public class StackBalance {

    /** Forces an unpaired {@code Object.<init>} (3a). */
    public static void discardNewObject() {
        new Object();
    }

    /** Forces {@code pop2} over a single category-2 value (3b). */
    public static void discardLong() {
        longVal();
    }

    private static long longVal() {
        return 42L;
    }
}
