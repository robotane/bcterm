package fr.univreunion.bcterm.bytecode;

/**
 * {@code dup} — pushes a copy of the topmost stack element.
 *
 * <p>Nikolić &amp; Spoto ICTAC 2012 Def 1, p.77; arc rule #1 of Fig 4
 * (everything aliased with the previous top is also aliased with the new top).
 */
public final class DupInstruction extends BytecodeInstruction {

    @Override
    public String toString() {
        return "dup";
    }
}
