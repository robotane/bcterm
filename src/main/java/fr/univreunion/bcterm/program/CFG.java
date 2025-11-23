package fr.univreunion.bcterm.program;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;

/**
 * Control-flow graph: an ordered list of basic blocks with successor edges.
 *
 * <p>The legacy DOT-export helpers ({@code toDOT}, {@code toTrimmedDOT})
 * depended on per-instruction analysis labels that are no longer attached to
 * the data classes. Visualisation will be reintroduced by a dedicated
 * {@code CFGRenderer} in a later phase if needed.
 */
public final class CFG {

    private final List<BasicBlock> blocks = new ArrayList<>();
    private final Map<BasicBlock, Set<BasicBlock>> edges = new HashMap<>();

    public void addBlock(BasicBlock block) {
        blocks.add(block);
        edges.putIfAbsent(block, new LinkedHashSet<>());
    }

    /**
     * Inserts {@code block} as the new entry (index 0), so {@link Method#getStartBlock}
     * returns it. Used to prepend a synthetic class-initialisation ({@code <clinit>})
     * trigger before a method body.
     */
    public void addEntryBlock(BasicBlock block) {
        blocks.add(0, block);
        edges.putIfAbsent(block, new LinkedHashSet<>());
    }

    public void addEdge(BasicBlock from, BasicBlock to) {
        edges.computeIfAbsent(from, k -> new LinkedHashSet<>()).add(to);
    }

    /** Removes the edge {@code from -> to} if present (no-op otherwise). */
    public void removeEdge(BasicBlock from, BasicBlock to) {
        Set<BasicBlock> succ = edges.get(from);
        if (succ != null) succ.remove(to);
    }

    public List<BasicBlock> getBlocks() {
        return Collections.unmodifiableList(blocks);
    }

    public Map<BasicBlock, Set<BasicBlock>> getEdges() {
        return Collections.unmodifiableMap(edges);
    }

    public Set<BasicBlock> successorsOf(BasicBlock block) {
        return Collections.unmodifiableSet(edges.getOrDefault(block, Collections.emptySet()));
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (BasicBlock block : blocks) {
            sb.append("Block ").append(block.getId()).append(":\n");
            for (BytecodeInstruction instr : block.getInstructions()) {
                sb.append("  ").append(instr).append('\n');
            }
            Set<BasicBlock> succ = edges.getOrDefault(block, Collections.emptySet());
            if (!succ.isEmpty()) {
                sb.append("Successors: ");
                for (BasicBlock s : succ) {
                    sb.append("Block ").append(s.getId()).append(' ');
                }
                sb.append('\n');
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
