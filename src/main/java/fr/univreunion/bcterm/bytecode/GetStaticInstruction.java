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
    /** Declaring class of the static field — its first access triggers that class's {@code <clinit>}. */
    private final String owner;

    public GetStaticInstruction(boolean primitive) {
        this(primitive, null);
    }

    public GetStaticInstruction(boolean primitive, String owner) {
        this.primitive = primitive;
        this.owner = owner;
    }

    public boolean isPrimitive() {
        return primitive;
    }

    /** The class whose static field is read ({@code null} if not recorded). */
    public String getOwner() {
        return owner;
    }

    @Override
    public String toString() {
        return "getstatic";
    }
}
