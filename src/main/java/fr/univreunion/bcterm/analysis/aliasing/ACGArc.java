package fr.univreunion.bcterm.analysis.aliasing;

/**
 * Arc of an {@link ACG}: propagates aliasing information from source(s) to a
 * destination node along one bytecode instruction.
 *
 * <p>Concrete implementations live under
 * {@code fr.univreunion.bcterm.analysis.aliasing.arcs} — one class per
 * propagation rule of Fig 4 (1-1 arcs, rules #1-15) and Fig 5 (2-1 arcs,
 * rules #16-18) of Nikolić &amp; Spoto ICTAC 2012.
 */
public abstract class ACGArc {
    // TODO Phase 3 — common arc interface.
}
