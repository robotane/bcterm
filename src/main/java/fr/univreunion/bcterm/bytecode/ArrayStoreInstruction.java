package fr.univreunion.bcterm.bytecode;

/**
 * Array element store ({@code iastore, lastore, fastore, dastore, bastore,
 * castore, sastore, aastore}) — pops a value, an index and an array reference.
 *
 * <p>Stack effect: pop 3, push 0. Path-length (Spoto-Mesnard-Payet TOPLAS 2010,
 * footnote 2): an array's path-length is its length, which is unchanged by
 * storing into an existing slot. The surviving stack and all locals are
 * therefore left unchanged (sound: no path-length grows). Reference stores
 * ({@code aastore}) could in principle build sharing through the array; the
 * length-based model does not track element chains, so this remains sound for
 * termination of array-length-bounded loops.
 */
public final class ArrayStoreInstruction extends BytecodeInstruction {

    private final boolean referenceElement;

    public ArrayStoreInstruction(boolean referenceElement) {
        this.referenceElement = referenceElement;
    }

    public boolean isReferenceElement() {
        return referenceElement;
    }

    @Override
    public String toString() {
        return referenceElement ? "aastore" : "iastore";
    }
}
