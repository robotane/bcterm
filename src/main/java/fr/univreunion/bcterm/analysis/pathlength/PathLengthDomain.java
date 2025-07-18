package fr.univreunion.bcterm.analysis.pathlength;

import java.util.List;
import java.util.Map;

import fr.univreunion.bcterm.analysis.fixpoint.AnalysisContext;
import fr.univreunion.bcterm.analysis.fixpoint.StackCallSummaryDomain;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.CallInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.program.BasicBlock;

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
    public PathLengthState transferEdge(BasicBlock from, BasicBlock to, PathLengthState input, AnalysisContext context) {
        List<BytecodeInstruction> toInstrs = to.getInstructions();
        if (toInstrs.isEmpty() || input.getStackSize() == 0) return copy(input);
        BytecodeInstruction first = toInstrs.get(0);
        boolean isNullBranch = first instanceof IfEqOfTypeInstruction;
        boolean isNonNullBranch = first instanceof IfNeOfTypeInstruction;
        if (!isNullBranch && !isNonNullBranch) return copy(input);
        PathLengthState result = copy(input);
        String testVar = result.peekStack();
        if (isNullBranch) {
            result.assignConst(testVar, 0);
        } else {
            result.addUpperBoundRelative(PathLengthState.ZERO, testVar, -1);
        }
        return result;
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
