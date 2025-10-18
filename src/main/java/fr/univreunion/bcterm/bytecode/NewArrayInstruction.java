package fr.univreunion.bcterm.bytecode;

/**
 * Array allocation ({@code newarray, anewarray, multianewarray}) — pops the
 * {@code dimensions} count operands (the requested lengths), pushes the new
 * array reference.
 *
 * <p>Stack effect: pop {@code dimensions}, push 1. Path-length
 * (Spoto-Mesnard-Payet TOPLAS 2010, footnote 2): an array's path-length is its
 * length, so a one-dimensional {@code newarray c} produces a reference whose
 * path-length equals the popped count: {@code so = si} (and {@code so ≥ 0}).
 * This ties a later {@code arraylength} back to the original allocation size.
 * For a multi-dimensional allocation only the outermost length is kept.
 */
public final class NewArrayInstruction extends BytecodeInstruction {

    private final int dimensions;

    public NewArrayInstruction() {
        this(1);
    }

    public NewArrayInstruction(int dimensions) {
        this.dimensions = Math.max(1, dimensions);
    }

    /** Number of length operands popped (1 for {@code newarray}/{@code anewarray}). */
    public int getDimensions() {
        return dimensions;
    }

    @Override
    public String toString() {
        return "newarray[" + dimensions + "]";
    }
}
