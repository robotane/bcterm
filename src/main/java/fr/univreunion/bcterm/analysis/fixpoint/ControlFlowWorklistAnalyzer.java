package fr.univreunion.bcterm.analysis.fixpoint;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Queue;

import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Intraprocedural CFG worklist fixpoint engine.
 *
 * This intentionally does not execute a JVM state. It propagates abstract states
 * over all CFG edges until entries and exits stabilize.
 */
public final class ControlFlowWorklistAnalyzer<S> {
    private final AbstractDomain<S> domain;
    private final SummaryRepository<S> summaries;

    public ControlFlowWorklistAnalyzer(AbstractDomain<S> domain) {
        this(domain, null);
    }

    public ControlFlowWorklistAnalyzer(AbstractDomain<S> domain, SummaryRepository<S> summaries) {
        this.domain = domain;
        this.summaries = summaries;
    }

    public ControlFlowAnalysisResult<S> analyze(Program program, Method method, S entryState) {
        return analyze(program, method, entryState, method.getName());
    }

    public ControlFlowAnalysisResult<S> analyze(Program program, Method method, S entryState, String callContext) {
        AnalysisContext context = new AnalysisContext(program, method, callContext, summaries);
        Map<BasicBlock, S> blockEntries = new LinkedHashMap<>();
        Map<BasicBlock, S> blockExits = new LinkedHashMap<>();
        Map<BytecodeInstruction, S> instructionEntries = new LinkedHashMap<>();
        Map<BytecodeInstruction, S> instructionExits = new LinkedHashMap<>();

        Queue<BasicBlock> worklist = new ArrayDeque<>();
        BasicBlock startBlock = method.getStartBlock();
        blockEntries.put(startBlock, domain.copy(entryState));
        worklist.add(startBlock);

        while (!worklist.isEmpty()) {
            BasicBlock block = worklist.remove();
            S entry = blockEntries.get(block);
            S exit = transferBlock(block, entry, context, instructionEntries, instructionExits);

            S previousExit = blockExits.get(block);
            if (previousExit != null && domain.same(previousExit, exit)) {
                continue;
            }
            blockExits.put(block, domain.copy(exit));

            for (BasicBlock successor : method.getBlockSuccessors(block)) {
                S propagated = domain.transferEdge(block, successor, exit, context);
                S previousEntry = blockEntries.get(successor);
                S nextEntry = previousEntry == null ? domain.copy(propagated) : domain.join(previousEntry, propagated);
                if (previousEntry == null || !domain.same(previousEntry, nextEntry)) {
                    blockEntries.put(successor, nextEntry);
                    worklist.add(successor);
                }
            }
        }

        return new ControlFlowAnalysisResult<>(blockEntries, blockExits, instructionEntries, instructionExits);
    }

    private S transferBlock(BasicBlock block, S entry, AnalysisContext context,
            Map<BytecodeInstruction, S> instructionEntries, Map<BytecodeInstruction, S> instructionExits) {
        S state = domain.copy(entry);
        for (BytecodeInstruction instruction : block.getInstructions()) {
            instructionEntries.put(instruction, domain.copy(state));
            state = domain.transfer(instruction, state, context);
            instructionExits.put(instruction, domain.copy(state));
        }
        return state;
    }
}
