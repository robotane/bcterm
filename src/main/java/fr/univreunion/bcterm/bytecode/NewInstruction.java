package fr.univreunion.bcterm.bytecode;

/**
 * {@code new κ} — allocates a fresh object of class κ and pushes its
 * reference.
 *
 * <p>Nikolić &amp; Spoto ICTAC 2012 Def 1, p.77; arc rule #2 of Fig 4 (the
 * fresh reference is not aliased with anything pre-existing).
 */
public final class NewInstruction extends BytecodeInstruction {

    private final String className;

    public NewInstruction(String className) {
        this.className = className;
    }

    public String getClassName() {
        return className;
    }

    @Override
    public String toString() {
        return "new " + className;
    }
}
