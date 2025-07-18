package fr.univreunion.bcterm.analysis.pathlength;

import java.util.List;
import java.util.Map;

import fr.univreunion.bcterm.analysis.fixpoint.AnalysisContext;
import fr.univreunion.bcterm.analysis.fixpoint.StackCallSummaryDomain;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.CallInstruction;

/**
 * Path-length domain adapter for the CFG worklist engine.
 */
public final class PathLengthDomain extends StackCallSummaryDomain<PathLengthState> {
    @Override
    public PathLengthState copy(PathLengthState state) {
        return state.copy();
    }

    @Override
    public PathLengthState join(PathLengthState left, PathLengthState right) {
        return left.union(right);
    }

    @Override
    public boolean same(PathLengthState left, PathLengthState right) {
        return left.equals(right);
    }

    @Override
    protected PathLengthState transferInstruction(BytecodeInstruction instruction, PathLengthState input,
            AnalysisContext context) {
        return PathLengthAbstractInterpreter.execute(instruction, input.copy(), context.getCallContext());
    }

    @Override
    protected String summaryReturnVariable(PathLengthState output, String callerReturnVariable, List<String> actuals) {
        return actuals.contains(callerReturnVariable) ? "__call_ret_" + output.getStackSize() : callerReturnVariable;
    }

    @Override
    protected void importSummary(PathLengthState output, PathLengthState summaryExit, Map<String, String> mapping,
            CallSummaryContext call) {
        output.instantiateFrom(summaryExit, mapping);
    }

    @Override
    protected void afterSummaryImport(PathLengthState output, CallSummaryContext call) {
        for (String actual : call.getActualsBottomToTop()) {
            output.projectOut(actual);
        }
        if (call.hasReturnValue() && !call.getSummaryReturnVariable().equals(call.getCallerReturnVariable())) {
            output.rename(call.getSummaryReturnVariable(), call.getCallerReturnVariable());
        }
    }
}
