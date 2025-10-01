package fr.univreunion.bcterm.bytecode;

/**
 * A binary integer operation whose result the path-length domain does not track
 * precisely: {@code rem} ({@code %}), {@code ushr} (logical right shift, not
 * floor-division for negatives), and the bitwise {@code and}/{@code or}/
 * {@code xor}.
 *
 * <p>All pop two integers and push one, exactly like {@code add}/{@code sub} for
 * every non-path-length analysis. Their path-length denotation leaves the result
 * a free integer (sound over-approximation) — modelling them is primarily about
 * keeping the abstract stack balanced (an unmodelled pop-two/push-one op leaves a
 * stray operand on the stack, which can derail the type-analysis fixpoint).
 */
public final class OpaqueIntOpInstruction extends BytecodeInstruction {

    private final String mnemonic;

    public OpaqueIntOpInstruction(String mnemonic) {
        this.mnemonic = mnemonic;
    }

    @Override
    public String toString() {
        return mnemonic;
    }
}
