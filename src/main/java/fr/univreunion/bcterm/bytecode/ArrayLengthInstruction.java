package fr.univreunion.bcterm.bytecode;

/**
 * {@code arraylength} — pops an array reference, pushes its length (an int).
 *
 * <p>Spoto-Mesnard-Payet TOPLAS 2010, footnote 2 (p.32): "In our implementation
 * we also consider variables bound to arrays. Their path-length is the length of
 * the array." Hence the pushed length equals the array reference's path-length:
 * {@code so = si} (and {@code so ≥ 0}). This identity is what lets an
 * {@code i < a.length} loop terminate — {@code a.length} is the array's
 * (loop-invariant, non-negative) path-length.
 */
public final class ArrayLengthInstruction extends BytecodeInstruction {

    @Override
    public String toString() {
        return "arraylength";
    }
}
