package fr.univreunion.bcterm.analysis.aliasing;

import java.util.Map;

import fr.univreunion.bcterm.analysis.fixpoint.AnalysisContext;
import fr.univreunion.bcterm.analysis.fixpoint.StackCallSummaryDomain;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;

/**
 * Aliasing domain adapter for the CFG worklist engine.
 */
public final class AliasingDomain extends StackCallSummaryDomain<AliasingState> {
    @Override
    public AliasingState copy(AliasingState state) {
        return state.copy();
    }

    @Override
    public AliasingState join(AliasingState left, AliasingState right) {
        return left.intersection(right);
    }

    @Override
    public boolean same(AliasingState left, AliasingState right) {
        return left.equals(right);
    }

    @Override
    protected AliasingState transferInstruction(BytecodeInstruction instruction, AliasingState input,
            AnalysisContext context) {
        return AliasingAbstractInterpreter.execute(instruction, input.copy(), context.getCallContext());
    }

    @Override
    protected void actualPopped(AliasingState output, String actual) {
        output.removeAliasesFor(actual);
    }

    @Override
    protected void importSummary(AliasingState output, AliasingState summaryExit, Map<String, String> mapping,
            CallSummaryContext call) {
        for (AliasPair pair : summaryExit.getAliasPairs()) {
            String left = mapping.get(pair.getVar1());
            String right = mapping.get(pair.getVar2());
            if (left != null && right != null) {
                output.addAliasPair(left, right);
            }
        }
    }

    @Override
    protected String canonicalActual(AliasingState state, String actual) {
        for (String alias : state.getAliasesOf(actual)) {
            if (!alias.startsWith("s")) {
                return alias;
            }
        }
        return actual;
    }
}
