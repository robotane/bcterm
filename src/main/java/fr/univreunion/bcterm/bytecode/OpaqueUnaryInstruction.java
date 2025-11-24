package fr.univreunion.bcterm.bytecode;

/**
 * A unary numeric conversion whose result the path-length domain does not track
 * precisely — the unary analogue of {@link OpaqueIntOpInstruction}.
 *
 * <p>Covers every JVM numeric conversion <em>except</em> the exact widening
 * {@code i2l} (int → long, value-preserving under the no-wrap idealisation,
 * modelled as an identity). The two unsound families it captures are:
 * <ul>
 *   <li><b>Conversions involving floating point</b> ({@code i2f}, {@code i2d},
 *       {@code l2f}, {@code l2d}, {@code f2d}, {@code d2f}, {@code f2i},
 *       {@code f2l}, {@code d2i}, {@code d2l}) — a {@code float}/{@code double}
 *       has no meaningful path length (Spoto-Mesnard-Payet TOPLAS 2010 abstracts
 *       integers by value and references by heap depth; neither models IEEE
 *       rounding), so any value crossing the floating-point boundary is free.</li>
 *   <li><b>Narrowing integer conversions</b> ({@code l2i}, {@code i2b},
 *       {@code i2c}, {@code i2s}) — these truncate / wrap modulo the target
 *       width, so the result is <em>not</em> the source value (e.g.
 *       {@code (byte)(i - 256) == (byte) i}); treating them as the identity is
 *       unsound (it can manufacture a spurious decrease).</li>
 * </ul>
 *
 * <p>Pops one operand and pushes one result, exactly like {@link NegInstruction}
 * for every non-path-length analysis (a scalar in, a scalar out — no heap effect,
 * net-zero stack depth). Its path-length denotation leaves the result a free value
 * (sound over-approximation); see {@code PathLengthDenotation.denotOpaqueUnary}.
 */
public final class OpaqueUnaryInstruction extends BytecodeInstruction {

    private final String mnemonic;

    public OpaqueUnaryInstruction(String mnemonic) {
        this.mnemonic = mnemonic;
    }

    @Override
    public String toString() {
        return mnemonic;
    }
}
