package fr.univreunion.bcterm.clp;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

import fr.univreunion.bcterm.analysis.aliasing.AliasingDomain;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityDomain;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityState;
import fr.univreunion.bcterm.analysis.fixpoint.AbstractDomain;
import fr.univreunion.bcterm.analysis.fixpoint.ControlFlowAnalysisResult;
import fr.univreunion.bcterm.analysis.fixpoint.MethodSummary;
import fr.univreunion.bcterm.analysis.fixpoint.ProgramSummaryAnalyzer;
import fr.univreunion.bcterm.analysis.fixpoint.StackFrameState;
import fr.univreunion.bcterm.analysis.fixpoint.SummaryRepository;
import fr.univreunion.bcterm.analysis.pathlength.PathLengthDomain;
import fr.univreunion.bcterm.analysis.pathlength.PathLengthState;
import fr.univreunion.bcterm.analysis.sharing.SharingDomain;
import fr.univreunion.bcterm.analysis.sharing.SharingState;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.Constants;
import fr.univreunion.bcterm.util.GenerationOptions;

/**
 * Runs the preliminary analyses required by the CLP(PL) exporter.
 */
public final class ClpPlAnalysisPipeline {
    private ClpPlAnalysisPipeline() {
    }

    public static void runPreliminaryAnalyses(Program program) {
        GenerationOptions.withoutMemoryGraphs(() -> {
            clearAnalysisResults(program);
            runAndAttach(program, new AliasingDomain(), m -> new AliasingState(),
                    Constants.ANALYSIS_RESULT_ALIAS_PAIRS);
            runAndAttach(program, new SharingDomain(),
                    m -> SharingState.forMethodEntry(m.getSignature()),
                    Constants.ANALYSIS_RESULT_SHARING_PAIRS);
            runAndAttach(program, new CyclicityDomain(),
                    m -> CyclicityState.forMethodEntry(m.getSignature()),
                    Constants.ANALYSIS_RESULT_CYCLIC_VARS);
            runAndAttach(program, new PathLengthDomain(),
                    m -> new PathLengthState(),
                    Constants.ANALYSIS_RESULT_PATH_LENGTH);
            return null;
        });
    }

    private static <S extends StackFrameState> void runAndAttach(Program program, AbstractDomain<S> domain,
            Function<Method, S> entryFactory, String resultKey) {
        Map<String, S> entries = new LinkedHashMap<>();
        for (Method method : program.getMethods().values()) {
            entries.put(method.getName(), entryFactory.apply(method));
        }

        SummaryRepository<S> summaries = new ProgramSummaryAnalyzer<>(domain).analyze(program, entries);
        for (MethodSummary<S> summary : summaries.asMap().values()) {
            ControlFlowAnalysisResult<S> result = summary.getAnalysisResult();
            if (result == null) {
                continue;
            }
            for (Map.Entry<BytecodeInstruction, S> entry : result.getInstructionEntries().entrySet()) {
                BytecodeInstruction instruction = entry.getKey();
                S state = domain.copy(entry.getValue());
                instruction.addAnalysisResult(Constants.ANALYSIS_RESULT_STACK_SIZE, state.getStackSize());
                instruction.addAnalysisResult(resultKey, payloadFor(resultKey, state));
            }
        }
    }

    private static Object payloadFor(String resultKey, StackFrameState state) {
        if (Constants.ANALYSIS_RESULT_ALIAS_PAIRS.equals(resultKey)) {
            return ((AliasingState) state).getAliasPairs();
        }
        if (Constants.ANALYSIS_RESULT_SHARING_PAIRS.equals(resultKey)) {
            return ((SharingState) state).getSharingPairs();
        }
        if (Constants.ANALYSIS_RESULT_CYCLIC_VARS.equals(resultKey)) {
            return ((CyclicityState) state).getCyclicVariables();
        }
        if (Constants.ANALYSIS_RESULT_PATH_LENGTH.equals(resultKey)) {
            return state;
        }
        return state;
    }

    private static void clearAnalysisResults(Program program) {
        for (Method method : program.getMethods().values()) {
            for (BasicBlock block : method.getCfg().getBlocks()) {
                for (BytecodeInstruction instruction : block.getInstructions()) {
                    instruction.clearAnalysisResults();
                }
            }
        }
    }
}
