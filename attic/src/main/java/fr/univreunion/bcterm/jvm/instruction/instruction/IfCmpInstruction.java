package fr.univreunion.bcterm.jvm.instruction;

import fr.univreunion.bcterm.jvm.state.IntegerValue;
import fr.univreunion.bcterm.jvm.state.JVMState;
import fr.univreunion.bcterm.jvm.state.Value;

/**
 * if_icmpXX — compares the two topmost integers on the operand stack.
 * JVM convention: value2 = top, value1 = second; condition is value1 op value2.
 * Pops both if the condition holds (returns true), leaves stack unchanged otherwise.
 */
public class IfCmpInstruction extends BytecodeInstruction {

    public enum Op { EQ, NE, LT, LE, GT, GE }

    private final Op op;

    public IfCmpInstruction(Op op) {
        this.op = op;
    }

    public Op getOp() {
        return op;
    }

    @Override
    public boolean execute(JVMState state) {
        if (state.getStackSize() < 2) return false;
        // peek without popping first, then pop only if condition holds
        Value topVal    = state.getStackElement(0); // value2
        Value secondVal = state.getStackElement(1); // value1
        int v2 = (topVal    instanceof IntegerValue) ? ((IntegerValue) topVal).getValue().intValue()    : 0;
        int v1 = (secondVal instanceof IntegerValue) ? ((IntegerValue) secondVal).getValue().intValue() : 0;
        boolean holds;
        switch (op) {
            case EQ: holds = v1 == v2; break;
            case NE: holds = v1 != v2; break;
            case LT: holds = v1  < v2; break;
            case LE: holds = v1 <= v2; break;
            case GT: holds = v1  > v2; break;
            case GE: holds = v1 >= v2; break;
            default: holds = false;
        }
        if (holds) {
            state.popStack(); // pop value2
            state.popStack(); // pop value1
        }
        return holds;
    }

    public Op negation() {
        switch (op) {
            case EQ: return Op.NE;
            case NE: return Op.EQ;
            case LT: return Op.GE;
            case GE: return Op.LT;
            case GT: return Op.LE;
            case LE: return Op.GT;
            default: throw new IllegalStateException();
        }
    }

    @Override
    public String toString() {
        switch (op) {
            case EQ: return "if_icmpeq";
            case NE: return "if_icmpne";
            case LT: return "if_icmplt";
            case LE: return "if_icmple";
            case GT: return "if_icmpgt";
            case GE: return "if_icmpge";
            default: return "if_icmp?";
        }
    }
}
