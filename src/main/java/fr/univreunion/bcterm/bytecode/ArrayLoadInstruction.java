package fr.univreunion.bcterm.bytecode;

/**
 * Array element load ({@code iaload, laload, faload, daload, baload, caload,
 * saload, aaload}) — pops an index and an array reference, pushes the element.
 *
 * <p>Stack effect: pop 2, push 1. Path-length (Spoto-Mesnard-Payet TOPLAS 2010,
 * footnote 2): the array's path-length is its length, so an element is not
 * bounded by it; the loaded value is left free — a free integer for a primitive
 * element, a fresh non-negative reference ({@code ≥ 0}) for {@code aaload}.
 */
public final class ArrayLoadInstruction extends BytecodeInstruction {

    private final boolean referenceElement;

    public ArrayLoadInstruction(boolean referenceElement) {
        this.referenceElement = referenceElement;
    }

    /** Whether the element type is a reference ({@code aaload}) rather than a primitive. */
    public boolean isReferenceElement() {
        return referenceElement;
    }

    @Override
    public String toString() {
        return referenceElement ? "aaload" : "iaload";
    }
}
