package fr.univreunion.bcterm.bytecode;

/**
 * {@code pop} / {@code pop2} — discards the top {@code count} stack slots.
 *
 * <p>Modelling {@code pop} is necessary for a faithful abstract stack: javac
 * emits a {@code pop} after a statement-expression whose value is unused (e.g. a
 * discarded non-void call result like {@code list.append(x);}). Without it the
 * discarded value lingers on the abstract stack, where — because pair-sharing is
 * tracked transitively — it can spuriously link two otherwise-disjoint operands
 * (and so contaminate cyclicity). {@code count} is 1 for {@code pop}; for
 * {@code pop2} it is width-resolved in {@code ClassFileImporter.pop2For} from the
 * verifier frame — 1 when the top is a category-2 value (a {@code long}/{@code double},
 * one element in the abstract stack), 2 when it is two category-1 values.
 */
public final class PopInstruction extends BytecodeInstruction {

    private final int count;

    public PopInstruction() {
        this(1);
    }

    public PopInstruction(int count) {
        this.count = count;
    }

    /** Number of stack slots discarded (1 for pop, 2 for pop2). */
    public int getCount() {
        return count;
    }

    @Override
    public String toString() {
        return count == 2 ? "pop2" : "pop";
    }
}
