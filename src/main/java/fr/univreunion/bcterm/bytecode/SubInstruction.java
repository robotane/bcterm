package fr.univreunion.bcterm.bytecode;

/**
 * {@code sub} — integer subtraction of the two topmost stack values
 * ({@code si_{m-2} - si_{m-1}}).
 *
 * <p>Spoto-Mesnard-Payet TOPLAS 2010 Def 1, p.10: arithmetic bytecodes
 * {@code add}, {@code sub}, {@code mul}, {@code div} are treated uniformly;
 * only their abstract effect on the path-length polyhedron differs (see
 * Def 37). For every other analysis (sharing, cyclicity, typing, aliasing)
 * {@code sub} behaves exactly like {@code add}: it pops two integers and pushes
 * one integer, touching no references. Only {@link
 * fr.univreunion.bcterm.analysis.pathlength.PathLengthDenotation#denotSub}
 * differs from {@code add} — it subtracts the two operand path lengths instead
 * of summing them, which is what ranks {@code i = i - k} counter loops.
 */
public final class SubInstruction extends BytecodeInstruction {

    @Override
    public String toString() {
        return "sub";
    }
}
