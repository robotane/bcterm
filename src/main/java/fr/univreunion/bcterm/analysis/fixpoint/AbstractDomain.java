package fr.univreunion.bcterm.analysis.fixpoint;

import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.program.BasicBlock;

/**
 * Domain contract for the CFG worklist analyzer.
 *
 * Implementations must treat transfer input as immutable from the caller's
 * perspective and return a fresh or safely-owned state.
 */
public interface AbstractDomain<S> {
    S copy(S state);

    S join(S left, S right);

    boolean same(S left, S right);

    S transfer(BytecodeInstruction instruction, S input, AnalysisContext context);

    default S transferEdge(BasicBlock from, BasicBlock to, S input, AnalysisContext context) {
        return copy(input);
    }
}
