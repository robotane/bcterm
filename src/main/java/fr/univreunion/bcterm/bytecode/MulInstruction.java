package fr.univreunion.bcterm.bytecode;

/**
 * {@code mul} — integer multiplication of the two topmost stack values
 * ({@code si_{m-2} * si_{m-1}}).
 *
 * <p>Spoto-Mesnard-Payet TOPLAS 2010 Def 1, p.10: arithmetic bytecodes are
 * treated uniformly; only their abstract effect on the path-length polyhedron
 * differs. For every other analysis (sharing, cyclicity, typing, aliasing)
 * {@code mul} behaves exactly like {@code add}/{@code sub}: it pops two integers
 * and pushes one integer, touching no references.
 *
 * <p>Multiplication is non-linear in general, so the polyhedral domain cannot
 * represent {@code so = x * y} exactly. {@link
 * fr.univreunion.bcterm.analysis.pathlength.PathLengthDenotation#denotMul} is
 * therefore exact only when one operand is a known constant
 * ({@code so = c * si}); otherwise the result is a free integer (sound
 * over-approximation).
 */
public final class MulInstruction extends BytecodeInstruction {

    @Override
    public String toString() {
        return "mul";
    }
}
