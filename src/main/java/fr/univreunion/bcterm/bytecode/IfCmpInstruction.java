package fr.univreunion.bcterm.bytecode;

/**
 * {@code if_icmpXX} — compares the two topmost integer values on the stack.
 *
 * <p>JVM convention: {@code value2 = top}, {@code value1 = second}; the
 * branch is taken iff {@code value1 OP value2}. Both stack slots are
 * consumed regardless of outcome.
 *
 * <p>Six opcodes are encoded by {@link Op}; analyses treat them uniformly
 * via rule #7 of Fig 4 (Nikolić &amp; Spoto ICTAC 2012, p.77). The
 * complementary {@link #negation()} is required by the importer when the
 * fall-through edge is taken.
 */
public final class IfCmpInstruction extends BytecodeInstruction {

    public enum Op {
        EQ, NE, LT, LE, GT, GE;

        Op flip() {
            switch (this) {
                case EQ: return NE;
                case NE: return EQ;
                case LT: return GE;
                case LE: return GT;
                case GT: return LE;
                case GE: return LT;
                default: throw new IllegalStateException();
            }
        }
    }

    private final Op op;

    public IfCmpInstruction(Op op) {
        this.op = op;
    }

    public Op getOp() {
        return op;
    }

    public IfCmpInstruction negation() {
        return new IfCmpInstruction(op.flip());
    }

    @Override
    public String toString() {
        return "if_icmp" + op.name().toLowerCase();
    }
}
