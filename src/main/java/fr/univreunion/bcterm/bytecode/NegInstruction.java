package fr.univreunion.bcterm.bytecode;

/**
 * {@code ineg} / {@code lneg} / {@code fneg} / {@code dneg} — numeric negation:
 * pop a number, push its negation. Stack effect: pop 1, push 1.
 *
 * <p>Path-length (Def 24 of Spoto-Mesnard-Payet TOPLAS 2010, {@code len(i) = i}):
 * the result is exactly {@code -operand}, modelled precisely by the polyhedral
 * denotation ({@code so = -si}). The structural analyses (sharing/aliasing/
 * cyclicity/typing/nullness) see a fresh, non-aliasing primitive — a negated
 * number shares with nothing.
 */
public final class NegInstruction extends BytecodeInstruction {

    @Override
    public String toString() {
        return "neg";
    }
}
