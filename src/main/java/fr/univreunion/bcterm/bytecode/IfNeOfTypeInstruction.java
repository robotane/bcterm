package fr.univreunion.bcterm.bytecode;

/**
 * {@code ifne t} — branches when the topmost stack value is non-zero (for
 * {@code int}) or non-null (for reference types). Complementary to
 * {@link IfEqOfTypeInstruction}.
 *
 * <p>Nikolić &amp; Spoto ICTAC 2012 Def 1, p.77; arc rule #7 of Fig 4.
 */
public final class IfNeOfTypeInstruction extends BytecodeInstruction {

    private final ConditionalOperand operand;

    public IfNeOfTypeInstruction(ConditionalOperand operand) {
        this.operand = operand;
    }

    public ConditionalOperand getOperand() {
        return operand;
    }

    @Override
    public String toString() {
        return operand == ConditionalOperand.NULL_REFERENCE ? "ifne null" : "ifne 0";
    }
}
