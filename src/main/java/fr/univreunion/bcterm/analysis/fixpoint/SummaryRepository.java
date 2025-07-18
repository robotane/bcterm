package fr.univreunion.bcterm.analysis.fixpoint;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import fr.univreunion.bcterm.program.Method;

/**
 * Mutable summary table shared during an interprocedural fixpoint iteration.
 */
public final class SummaryRepository<S> {
    private final AbstractDomain<S> domain;
    private final Map<String, MethodSummary<S>> summaries = new LinkedHashMap<>();

    public SummaryRepository(AbstractDomain<S> domain) {
        this.domain = domain;
    }

    public MethodSummary<S> get(Method method) {
        return summaries.get(key(method));
    }

    public MethodSummary<S> get(String methodName) {
        return summaries.get(methodName);
    }

    public boolean put(Method method, S entryState, S exitState) {
        return put(method, entryState, exitState, null);
    }

    public boolean put(Method method, S entryState, S exitState, ControlFlowAnalysisResult<S> analysisResult) {
        String key = key(method);
        MethodSummary<S> previous = summaries.get(key);
        MethodSummary<S> next = new MethodSummary<>(method, domain.copy(entryState), domain.copy(exitState),
                analysisResult);
        if (previous != null
                && domain.same(previous.getEntryState(), next.getEntryState())
                && domain.same(previous.getExitState(), next.getExitState())) {
            return false;
        }
        summaries.put(key, next);
        return true;
    }

    public Map<String, MethodSummary<S>> asMap() {
        return Collections.unmodifiableMap(summaries);
    }

    private static String key(Method method) {
        return method.getName();
    }
}
