package fr.univreunion.bcterm.analysis.fixpoint;

import java.util.List;
import java.util.Map;

import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.CallInstruction;

/**
 * Base domain for analyses whose states model JVM locals/stack variables.
 *
 * The CFG worklist engine owns control-flow propagation. This class owns the
 * common method-call protocol: actual/formal mapping, stack consumption, return
 * slot creation and summary lookup. Domains keep only the semantic hooks needed
 * to instantiate their own abstract information.
 */
public abstract class StackCallSummaryDomain<S extends StackFrameState> implements AbstractDomain<S> {

    @Override
    public final S transfer(BytecodeInstruction instruction, S input, AnalysisContext context) {
        if (instruction instanceof CallInstruction && context.hasSummaries()) {
            MethodSummary<S> summary =
                    context.<S>getSummaries().get(((CallInstruction) instruction).getMethodName());
            if (summary != null) {
                return applyCallSummary((CallInstruction) instruction, input, summary);
            }
        }
        return transferInstruction(instruction, copy(input), context);
    }

    protected abstract S transferInstruction(BytecodeInstruction instruction, S input, AnalysisContext context);

    protected String nextStackVariable(S state) {
        return "s" + state.getStackSize();
    }

    protected String canonicalActual(S input, String actual) {
        return actual;
    }

    protected void actualPopped(S output, String actual) {
        // Default: popping a value only changes the stack.
    }

    protected String callerReturnVariable(S output, CallInstruction instruction, List<String> actuals) {
        return nextStackVariable(output);
    }

    protected String summaryReturnVariable(S output, String callerReturnVariable, List<String> actuals) {
        return callerReturnVariable;
    }

    protected abstract void importSummary(S output, S summaryExit, Map<String, String> formalToActual,
            CallSummaryContext call);

    protected void afterSummaryImport(S output, CallSummaryContext call) {
        // Default: the summary import is complete.
    }

    private S applyCallSummary(CallInstruction instruction, S input, MethodSummary<S> summary) {
        S output = copy(input);
        CallSite callSite = new CallSite(instruction);
        List<String> actuals = callSite.actualsBottomToTop(input.getStackVariables());
        Map<String, String> mapping = callSite.formalToActualMap(input.getStackVariables());
        for (Map.Entry<String, String> entry : mapping.entrySet()) {
            entry.setValue(canonicalActual(input, entry.getValue()));
        }

        for (int i = 0; i < callSite.actualCount(); i++) {
            actualPopped(output, output.popFromStack());
        }

        String callerReturn = null;
        String summaryReturn = null;
        if (!"void".equals(instruction.getReturnType())) {
            callerReturn = callerReturnVariable(output, instruction, actuals);
            summaryReturn = summaryReturnVariable(output, callerReturn, actuals);
            output.pushToStack(callerReturn);
            List<String> calleeStack = summary.getExitState().getStackVariables();
            if (!calleeStack.isEmpty()) {
                mapping.put(calleeStack.get(calleeStack.size() - 1), summaryReturn);
            }
        }

        CallSummaryContext call = new CallSummaryContext(instruction, actuals, callerReturn, summaryReturn);
        importSummary(output, summary.getExitState(), mapping, call);
        afterSummaryImport(output, call);
        return output;
    }

    public static final class CallSummaryContext {
        private final CallInstruction instruction;
        private final List<String> actualsBottomToTop;
        private final String callerReturnVariable;
        private final String summaryReturnVariable;

        private CallSummaryContext(CallInstruction instruction, List<String> actualsBottomToTop,
                String callerReturnVariable, String summaryReturnVariable) {
            this.instruction = instruction;
            this.actualsBottomToTop = actualsBottomToTop;
            this.callerReturnVariable = callerReturnVariable;
            this.summaryReturnVariable = summaryReturnVariable;
        }

        public CallInstruction getInstruction() {
            return instruction;
        }

        public List<String> getActualsBottomToTop() {
            return actualsBottomToTop;
        }

        public String getCallerReturnVariable() {
            return callerReturnVariable;
        }

        public String getSummaryReturnVariable() {
            return summaryReturnVariable;
        }

        public boolean hasReturnValue() {
            return callerReturnVariable != null;
        }
    }
}
