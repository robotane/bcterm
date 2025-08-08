package fr.univreunion.bcterm.bytecode;

/**
 * {@code load i} — pushes the value of local variable {@code l_i} onto the
 * stack.
 *
 * <p>Nikolić &amp; Spoto ICTAC 2012 Def 1, p.77; arc rule #3 of Fig 4.
 */
public final class LoadInstruction extends BytecodeInstruction {

    private final int index;

    public LoadInstruction(int index) {
        this.index = index;
    }

    public int getIndex() {
        return index;
    }

    @Override
    public String toString() {
        return "load " + index;
    }
}
