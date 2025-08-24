package fr.univreunion.bcterm.bytecode;

/**
 * {@code inc k x} — increments local variable {@code l_k} by constant {@code x}.
 *
 * <p>Nikolić &amp; Spoto ICTAC 2012 Def 1, p.77; arc rule #9 of Fig 4.
 * This instruction was not in the Phase 0 bytecode subset (which focused on
 * reference-manipulation instructions).  It is added here for completeness
 * of the aliasing analysis: rule #9 performs a substitution
 * {@code E[l_k − x / l_k]} on every alias expression containing {@code l_k}.
 */
public final class IncInstruction extends BytecodeInstruction {

    private final int index;
    private final int increment;

    public IncInstruction(int index, int increment) {
        this.index = index;
        this.increment = increment;
    }

    /** Local-variable slot to increment ({@code k} in {@code inc k x}). */
    public int getIndex() { return index; }

    /** Increment amount ({@code x} in {@code inc k x}). */
    public int getIncrement() { return increment; }

    @Override
    public String toString() {
        return "inc " + index + " " + increment;
    }
}
