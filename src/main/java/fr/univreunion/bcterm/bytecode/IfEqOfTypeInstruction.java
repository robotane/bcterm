package fr.univreunion.bcterm.bytecode;

/**
 * {@code ifeq t} — branches when the topmost stack value equals 0 (for
 * {@code int}) or {@code null} (for reference types).
 *
 * <p>Nikolić &amp; Spoto ICTAC 2012 Def 1, p.77: "ifeq and ifne are used in
 * complementary pairs at a conditional branch". The arc rule for both is #7
 * of Fig 4 (no aliasing change — the value is consumed without being aliased
 * anywhere).
 */
public final class IfEqOfTypeInstruction extends BytecodeInstruction {

    private final ConditionalOperand operand;

    public IfEqOfTypeInstruction(ConditionalOperand operand) {
        this.operand = operand;
    }

    public ConditionalOperand getOperand() {
        return operand;
    }

    @Override
    public String toString() {
        return operand == ConditionalOperand.NULL_REFERENCE ? "ifeq null" : "ifeq 0";
    }
}
