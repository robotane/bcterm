package fr.univreunion.bcterm.analysis.aliasing;

import java.util.List;

/**
 * Arc of an {@link ACG}: directed edge propagating aliasing information.
 *
 * <p>Def 12 and §4.1 of Nikolić &amp; Spoto ICTAC 2012: "E contains directed
 * arcs with one (1−1) or two (2−1) sources and always one sink.  Each arc has
 * a propagation rule i.e., a function over A, from the aliasing information at
 * its source(s) to the aliasing information at its sink."
 *
 * <p>Concrete implementations live in
 * {@code fr.univreunion.bcterm.analysis.aliasing.arcs} — one class per
 * propagation rule of Fig 4 (1-1 arcs, rules #1–#15) and Fig 5 (2-1 arcs,
 * rules #16–#18) of Nikolić &amp; Spoto ICTAC 2012.
 *
 * <p>Each arc stores:
 * <ul>
 *   <li>{@link #sources} — the list of source {@link ACGNode}s (1 or 2)</li>
 *   <li>{@link #destination} — the single sink {@link ACGNode}</li>
 * </ul>
 *
 * <p>The chaotic iteration driver ({@link AliasingAnalysis}) calls
 * {@link #propagate(List)} with the current states of all source nodes and
 * merges the result into the destination via join (⊔ = ∩).
 */
public abstract class ACGArc {

    protected final List<ACGNode> sources;
    protected final ACGNode destination;

    protected ACGArc(List<ACGNode> sources, ACGNode destination) {
        this.sources = sources;
        this.destination = destination;
    }

    /** The source nodes of this arc (1 for 1-1 arcs, 2 for 2-1 arcs). */
    public List<ACGNode> getSources() { return sources; }

    /** The destination (sink) node of this arc. */
    public ACGNode getDestination() { return destination; }

    /**
     * Computes the aliasing state at the destination from the source states.
     *
     * <p>The propagation function {@code Π} of this arc: maps the current
     * aliasing states {@code A_{n₁},…,A_{n_k}} at the source nodes to the
     * new state for the destination node.
     *
     * <p>Implementations must handle the case where a source state is
     * {@code null} (node not yet reached by iteration — treated as the ⊑-bottom
     * = all expressions, which in practice means the propagation returns all
     * expressions too, but since we use the "UNINITIALIZED = skip" strategy in
     * the driver, implementations receive only non-null states).
     *
     * @param sourceStates  current states at each source node, in the same order
     *                      as {@link #sources}
     * @return the propagated state for the destination
     */
    public abstract AliasingState propagate(List<AliasingState> sourceStates);
}
