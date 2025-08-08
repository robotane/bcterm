package fr.univreunion.bcterm.bytecode;

/**
 * {@code putfield f} — pops {@code v} then {@code l}; writes {@code l.f := v}.
 *
 * <p>Nikolić &amp; Spoto ICTAC 2012 Def 1, p.77; arc rule #6 of Fig 4 (the
 * only destructive update in the subset — also the source of the side-effect
 * 2-1 rule #18 of Fig 5).
 *
 * <p>Path-length destructive update is given by Spoto-Mesnard-Payet TOPLAS
 * 2010 Def 37 entry for {@code putfield} (p.31).
 */
public final class PutFieldInstruction extends BytecodeInstruction {

    private final String fieldName;

    public PutFieldInstruction(String fieldName) {
        this.fieldName = fieldName;
    }

    public String getFieldName() {
        return fieldName;
    }

    @Override
    public String toString() {
        return "putfield " + fieldName;
    }
}
