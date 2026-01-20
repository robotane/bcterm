package fr.univreunion.bcterm.program;

import java.util.Collections;
import java.util.List;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;

/**
 * A basic block: a maximal straight-line sequence of bytecode instructions
 * with branching only at the end.
 *
 * <p>The path-length paper (Spoto-Mesnard-Payet TOPLAS 2010 §3) explicitly
 * pre-processes bytecode into a CFG of basic blocks; the aliasing ACG of
 * Nikolić &amp; Spoto 2012 uses the same shape (Fig 2, p.4 of that paper).
 */
public final class BasicBlock {

    private final int id;
    private List<BytecodeInstruction> instructions;

    public BasicBlock(int id, List<BytecodeInstruction> instructions) {
        this.id = id;
        this.instructions = new java.util.ArrayList<>(instructions);
    }

    public int getId() {
        return id;
    }

    public List<BytecodeInstruction> getInstructions() {
        return Collections.unmodifiableList(instructions);
    }

    /**
     * Replaces this block's instruction list in place, preserving block identity
     * (and therefore every CFG edge keyed on it). Used by the static-invariant
     * hoisting pass to capture a loop-stable static field into a synthetic local
     * and rewrite its reads.
     */
    public void replaceInstructions(List<BytecodeInstruction> newInstructions) {
        this.instructions = new java.util.ArrayList<>(newInstructions);
    }
}
