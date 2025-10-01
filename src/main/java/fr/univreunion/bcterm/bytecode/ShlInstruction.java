package fr.univreunion.bcterm.bytecode;

/**
 * {@code shl} — arithmetic left shift of the second-from-top stack value by the
 * top value ({@code si_{m-2} << si_{m-1}}).
 *
 * <p>A left shift by a constant {@code k} is multiplication by {@code 2^k}, hence
 * linear: {@link
 * fr.univreunion.bcterm.analysis.pathlength.PathLengthDenotation#denotMul} with
 * {@code c = 2^k} models it exactly. With a non-constant shift amount the result
 * is left free. For every other analysis it behaves like the other binary integer
 * ops (pop two, push one).
 */
public final class ShlInstruction extends BytecodeInstruction {

    @Override
    public String toString() {
        return "shl";
    }
}
