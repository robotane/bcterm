package fr.univreunion.bcterm.bytecode;

/**
 * {@code shr} — arithmetic right shift of the second-from-top stack value by the
 * top value ({@code si_{m-2} >> si_{m-1}}).
 *
 * <p>An arithmetic right shift by a constant {@code k} is floor-division by
 * {@code 2^k} for operands of <em>any</em> sign, hence linear: {@link
 * fr.univreunion.bcterm.analysis.pathlength.PathLengthDenotation#denotDiv} with
 * {@code c = 2^k} models it exactly (it exposes the geometric decrease of
 * {@code while (i > 0) i >>= 1}). With a non-constant shift amount the result is
 * left free. For every other analysis it behaves like the other binary integer
 * ops (pop two, push one).
 */
public final class ShrInstruction extends BytecodeInstruction {

    @Override
    public String toString() {
        return "shr";
    }
}
