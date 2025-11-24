package fr.univreunion.bcterm.bytecode;

/**
 * {@code const c} — pushes a constant. The constant is either an {@code int}
 * or the {@code null} reference, encoded as {@link #isNull()} plus an integer
 * payload.
 *
 * <p>Nikolić &amp; Spoto ICTAC 2012 Def 1, p.77 ("const x pushes x on top of
 * stack"); arc rule #8 of Fig 4 ("const introduces no new alias because the
 * pushed value is fresh").
 *
 * <p>A third form, {@link #free()}, pushes a scalar of <em>unknown</em> value.
 * It carries no integer payload and its path length is left free — used for
 * {@code float}/{@code double} literals, which have no meaningful path length
 * (Spoto-Mesnard-Payet TOPLAS 2010 abstracts integers by value; IEEE rounding is
 * not modelled). For every non-path-length analysis it behaves like any other
 * pushed scalar (non-{@code null}, non-reference), so the only sites that must
 * distinguish it are those that read {@link #getIntValue()} as a known constant.
 */
public final class ConstInstruction extends BytecodeInstruction {

    private final boolean isNull;
    private final boolean isFree;
    private final int intValue;

    /** {@code const null}. */
    public ConstInstruction() {
        this.isNull = true;
        this.isFree = false;
        this.intValue = 0;
    }

    /** {@code const i} for integer constants. */
    public ConstInstruction(int intValue) {
        this.isNull = false;
        this.isFree = false;
        this.intValue = intValue;
    }

    private ConstInstruction(boolean isNull, boolean isFree, int intValue) {
        this.isNull = isNull;
        this.isFree = isFree;
        this.intValue = intValue;
    }

    /** {@code const ?} — a scalar whose value (hence path length) is unknown. */
    public static ConstInstruction free() {
        return new ConstInstruction(false, true, 0);
    }

    public boolean isNull() {
        return isNull;
    }

    /**
     * True for a {@link #free()} constant — its {@link #getIntValue()} is
     * meaningless; callers that pin a known integer must skip it.
     */
    public boolean isFree() {
        return isFree;
    }

    /**
     * Integer payload (defined only when {@link #isNull()} and {@link #isFree()}
     * are both {@code false}).
     */
    public int getIntValue() {
        return intValue;
    }

    @Override
    public String toString() {
        return isNull ? "const null" : isFree ? "const ?" : "const " + intValue;
    }
}
