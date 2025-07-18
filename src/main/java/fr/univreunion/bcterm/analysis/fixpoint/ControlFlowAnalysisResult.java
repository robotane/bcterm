package fr.univreunion.bcterm.analysis.fixpoint;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.program.BasicBlock;

/**
 * Fixpoint result for one method.
 */
public final class ControlFlowAnalysisResult<S> {
    private final Map<BasicBlock, S> blockEntries;
    private final Map<BasicBlock, S> blockExits;
    private final Map<BytecodeInstruction, S> instructionEntries;
    private final Map<BytecodeInstruction, S> instructionExits;

    ControlFlowAnalysisResult(Map<BasicBlock, S> blockEntries, Map<BasicBlock, S> blockExits,
            Map<BytecodeInstruction, S> instructionEntries, Map<BytecodeInstruction, S> instructionExits) {
        this.blockEntries = new LinkedHashMap<>(blockEntries);
        this.blockExits = new LinkedHashMap<>(blockExits);
        this.instructionEntries = new LinkedHashMap<>(instructionEntries);
        this.instructionExits = new LinkedHashMap<>(instructionExits);
    }

    public Map<BasicBlock, S> getBlockEntries() {
        return Collections.unmodifiableMap(blockEntries);
    }

    public Map<BasicBlock, S> getBlockExits() {
        return Collections.unmodifiableMap(blockExits);
    }

    public Map<BytecodeInstruction, S> getInstructionEntries() {
        return Collections.unmodifiableMap(instructionEntries);
    }

    public Map<BytecodeInstruction, S> getInstructionExits() {
        return Collections.unmodifiableMap(instructionExits);
    }
}
