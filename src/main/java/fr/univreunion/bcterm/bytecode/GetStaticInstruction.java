package fr.univreunion.bcterm.bytecode;

/**
 * {@code getstatic f} — pushes the value of a static field (pops nothing).
 *
 * <p>Stack effect: pop 0, push 1. Path-length: a static field's value is not
 * related to any operand, so the pushed slot is left free — a free integer for a
 * primitive field, a fresh non-negative reference ({@code ≥ 0}) otherwise.
 * Modelling it as a free (not constant) value is the sound choice: a static
 * field may change between reads, so it must not be treated as a fixed bound.
 */
public final class GetStaticInstruction extends BytecodeInstruction {

    private final boolean primitive;

    public GetStaticInstruction(boolean primitive) {
        this.primitive = primitive;
    }

    public boolean isPrimitive() {
        return primitive;
    }

    @Override
    public String toString() {
        return "getstatic";
    }
}
