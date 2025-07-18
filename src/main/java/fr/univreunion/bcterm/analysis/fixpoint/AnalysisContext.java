package fr.univreunion.bcterm.analysis.fixpoint;

import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Immutable context passed to abstract transfer functions.
 */
public final class AnalysisContext {
    private final Program program;
    private final Method method;
    private final String callContext;
    private final SummaryRepository<?> summaries;

    public AnalysisContext(Program program, Method method, String callContext) {
        this(program, method, callContext, null);
    }

    public AnalysisContext(Program program, Method method, String callContext, SummaryRepository<?> summaries) {
        this.program = program;
        this.method = method;
        this.callContext = callContext;
        this.summaries = summaries;
    }

    public Program getProgram() {
        return program;
    }

    public Method getMethod() {
        return method;
    }

    public String getCallContext() {
        return callContext;
    }

    @SuppressWarnings("unchecked")
    public <S> SummaryRepository<S> getSummaries() {
        return (SummaryRepository<S>) summaries;
    }

    public boolean hasSummaries() {
        return summaries != null;
    }
}
