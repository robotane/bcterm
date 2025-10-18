package fr.univreunion.bcterm.bytecode;

/**
 * {@code putstatic f} — pops a value and stores it into a static field.
 *
 * <p>Stack effect: pop 1, push 0. Path-length: writing a static field changes no
 * stack/local path-length, so the surviving stack and all locals are left
 * unchanged (sound).
 */
public final class PutStaticInstruction extends BytecodeInstruction {

    @Override
    public String toString() {
        return "putstatic";
    }
}
