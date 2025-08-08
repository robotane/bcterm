package fr.univreunion.bcterm.analysis.aliasing;

/**
 * Abstract Constraint Graph (ACG).
 *
 * <p>Def 12 of Nikolić &amp; Spoto ICTAC 2012, p.80: the ACG carries one node
 * per program point and one arc per bytecode instruction. Arcs are either
 * <em>1-1</em> (one source, one destination — single-block bytecodes,
 * Fig 4 rules #1-15) or <em>2-1</em> (callsite arcs, Fig 5 rules #16-18).
 *
 * <p>Solving the ACG yields the aliasing solution {@code A_τ} at each node
 * via chaotic iteration (Def 13).
 */
public final class ACG {
    // TODO Phase 3 — Nikolić-Spoto ICTAC 2012, Def 12.
    private ACG() {}
}
