package fr.univreunion.bcterm.analysis.fixpoint;

import java.util.LinkedHashMap;
import java.util.Map;

import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Computes method summaries by repeatedly analyzing methods until summaries are
 * stable.
 *
 * This is the interprocedural driver. At this stage domains may ignore the
 * summary table; call-sensitive domains can consult it via AnalysisContext.
 */
public final class ProgramSummaryAnalyzer<S> {
    private static final int MAX_SUMMARY_ITERATIONS = 100;

    private final AbstractDomain<S> domain;

    public ProgramSummaryAnalyzer(AbstractDomain<S> domain) {
        this.domain = domain;
    }

    public SummaryRepository<S> analyze(Program program, Map<String, S> methodEntries) {
        SummaryRepository<S> summaries = new SummaryRepository<>(domain);
        boolean changed;
        int iteration = 0;
        do {
            changed = false;
            for (Method method : program.getMethods().values()) {
                S entry = methodEntries.get(method.getName());
                if (entry == null) {
                    continue;
                }

                ControlFlowAnalysisResult<S> result =
                        new ControlFlowWorklistAnalyzer<>(domain, summaries).analyze(program, method, entry);
                S exit = joinTerminalExits(method, result);
                changed |= summaries.put(method, entry, exit, result);
            }
            iteration++;
            if (iteration > MAX_SUMMARY_ITERATIONS) {
                throw new IllegalStateException("Program summary analysis did not converge after "
                        + MAX_SUMMARY_ITERATIONS + " iterations");
            }
        } while (changed);

        return summaries;
    }

    public SummaryRepository<S> analyzeFromSingleEntry(Program program, String methodName, S entryState) {
        Map<String, S> entries = new LinkedHashMap<>();
        entries.put(methodName, entryState);
        return analyze(program, entries);
    }

    private S joinTerminalExits(Method method, ControlFlowAnalysisResult<S> result) {
        S joined = null;
        for (Map.Entry<BasicBlock, S> entry : result.getBlockExits().entrySet()) {
            BasicBlock block = entry.getKey();
            if (!method.getBlockSuccessors(block).isEmpty()) {
                continue;
            }
            joined = joined == null ? domain.copy(entry.getValue()) : domain.join(joined, entry.getValue());
        }

        if (joined != null) {
            return joined;
        }

        for (S exit : result.getBlockExits().values()) {
            joined = joined == null ? domain.copy(exit) : domain.join(joined, exit);
        }

        if (joined == null) {
            throw new IllegalStateException("Method has no reachable exit state: " + method.getName());
        }
        return joined;
    }
}
