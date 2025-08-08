package fr.univreunion.bcterm.bytecode;

/**
 * {@code getfield f} — pops a reference {@code l}, pushes {@code l.f}.
 *
 * <p>Nikolić &amp; Spoto ICTAC 2012 Def 1, p.77; arc rule #5 of Fig 4. Also
 * cited by Spoto-Mesnard-Payet TOPLAS 2010 Def 37 (path-length transfer:
 * "{@code l(top) = max(0, l(receiver) − 1)} when the field is non-null").
 *
 * <p>{@link #fieldType} keeps the static type of the field; the analyses use
 * it to skip primitive fields ({@link fr.univreunion.bcterm.analysis.typing.TypeAnalysis}).
 */
public final class GetFieldInstruction extends BytecodeInstruction {

    private final String fieldName;
    private final String fieldType;

    /** Field of reference type (default). */
    public GetFieldInstruction(String fieldName) {
        this(fieldName, "ref");
    }

    public GetFieldInstruction(String fieldName, String fieldType) {
        this.fieldName = fieldName;
        this.fieldType = fieldType;
    }

    public String getFieldName() {
        return fieldName;
    }

    public String getFieldType() {
        return fieldType;
    }

    /** {@code true} when {@link #fieldType} is the internal {@code "prim"} sentinel. */
    public boolean isPrimitiveField() {
        return "prim".equals(fieldType);
    }

    @Override
    public String toString() {
        return "getfield " + fieldName;
    }
}
