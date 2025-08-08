package fr.univreunion.bcterm.analysis.fixpoint;

import fr.univreunion.bcterm.program.Method;

/**
 * Abstract method summary.
 *
 * The state type is domain-specific. For preliminary analyses it represents the
 * abstract state at method exit; for path-length it will later become a
 * relational summary.
 */
public final class MethodSummary<S> {
    private final Method method;
    private final S entryState;
    private final S exitState;
    private final ControlFlowAnalysisResult<S> analysisResult;

    public MethodSummary(Method method, S entryState, S exitState) {
        this(method, entryState, exitState, null);
    }

    public MethodSummary(Method method, S entryState, S exitState, ControlFlowAnalysisResult<S> analysisResult) {
        this.method = method;
        this.entryState = entryState;
        this.exitState = exitState;
        this.analysisResult = analysisResult;
    }

    public Method getMethod() {
        return method;
    }

    public S getEntryState() {
        return entryState;
    }

    public S getExitState() {
        return exitState;
    }

    public ControlFlowAnalysisResult<S> getAnalysisResult() {
        return analysisResult;
    }
}
