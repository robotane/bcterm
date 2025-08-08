package fr.univreunion.bcterm.bytecode;

/**
 * {@code const c} — pushes a constant. The constant is either an {@code int}
 * or the {@code null} reference, encoded as {@link #isNull()} plus an integer
 * payload.
 *
 * <p>Nikolić &amp; Spoto ICTAC 2012 Def 1, p.77 ("const x pushes x on top of
 * stack"); arc rule #8 of Fig 4 ("const introduces no new alias because the
 * pushed value is fresh").
 */
public final class ConstInstruction extends BytecodeInstruction {

    private final boolean isNull;
    private final int intValue;

    /** {@code const null}. */
    public ConstInstruction() {
        this.isNull = true;
        this.intValue = 0;
    }

    /** {@code const i} for integer constants. */
    public ConstInstruction(int intValue) {
        this.isNull = false;
        this.intValue = intValue;
    }

    public boolean isNull() {
        return isNull;
    }

    /** Integer payload (defined only when {@link #isNull()} is {@code false}). */
    public int getIntValue() {
        return intValue;
    }

    @Override
    public String toString() {
        return isNull ? "const null" : "const " + intValue;
    }
}
