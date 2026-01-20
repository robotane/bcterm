package fr.univreunion.bcterm.bytecode;

/**
 * {@code putstatic f} — pops a value and stores it into a static field.
 *
 * <p>Stack effect: pop 1, push 0. Path-length: writing a static field changes no
 * stack/local path-length, so the surviving stack and all locals are left
 * unchanged (sound).
 */
public final class PutStaticInstruction extends BytecodeInstruction {

    /** Declaring class of the static field — its first access triggers that class's {@code <clinit>}. */
    private final String owner;
    /** Field name (e.g. {@code BOUND}); {@code null} if not recorded. */
    private final String name;

    public PutStaticInstruction() {
        this(null, null);
    }

    public PutStaticInstruction(String owner) {
        this(owner, null);
    }

    public PutStaticInstruction(String owner, String name) {
        this.owner = owner;
        this.name = name;
    }

    /** The class whose static field is written ({@code null} if not recorded). */
    public String getOwner() {
        return owner;
    }

    /** The static field's name ({@code null} if not recorded). */
    public String getName() {
        return name;
    }

    /** Stable identity {@code owner.name} of the field, or {@code null} if either part is missing. */
    public String fieldKey() {
        return (owner == null || name == null) ? null : owner + "." + name;
    }

    @Override
    public String toString() {
        return "putstatic";
    }
}
