package fr.univreunion.bcterm.bytecode;

/**
 * {@code store i} — pops the topmost stack value into local variable
 * {@code l_i}.
 *
 * <p>Nikolić &amp; Spoto ICTAC 2012 Def 1, p.77; arc rule #4 of Fig 4.
 */
public final class StoreInstruction extends BytecodeInstruction {

    private final int index;

    public StoreInstruction(int index) {
        this.index = index;
    }

    public int getIndex() {
        return index;
    }

    @Override
    public String toString() {
        return "store " + index;
    }
}
