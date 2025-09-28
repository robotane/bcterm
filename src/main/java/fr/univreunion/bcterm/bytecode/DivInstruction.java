package fr.univreunion.bcterm.bytecode;

/**
 * {@code div} — integer division of the two topmost stack values
 * ({@code si_{m-2} / si_{m-1}}, truncated toward zero).
 *
 * <p>Spoto-Mesnard-Payet TOPLAS 2010 Def 1, p.10: arithmetic bytecodes are
 * treated uniformly; only their abstract effect on the path-length polyhedron
 * differs. For every other analysis (sharing, cyclicity, typing, aliasing)
 * {@code div} behaves exactly like {@code add}/{@code sub}: it pops two integers
 * and pushes one integer, touching no references.
 *
 * <p>{@link
 * fr.univreunion.bcterm.analysis.pathlength.PathLengthDenotation#denotDiv} is
 * exact only when the divisor is a known positive constant {@code c}: then
 * {@code c*so <= si <= c*so + (c-1)} (a linear bound that exposes the geometric
 * decrease of {@code while (i > 0) i = i / 2}). Otherwise the result is a free
 * integer (sound over-approximation).
 */
public final class DivInstruction extends BytecodeInstruction {

    @Override
    public String toString() {
        return "div";
    }
}
