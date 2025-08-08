package fr.univreunion.bcterm.analysis.aliasing;

/**
 * Entry point: build the {@link ACG} for a program and solve it by chaotic
 * iteration.
 *
 * <p>Def 13 of Nikolić &amp; Spoto ICTAC 2012, p.81:
 * <blockquote>
 *   The aliasing solution is the least fixpoint of the worklist computed by
 *   re-firing the propagation function of each arc until no node changes.
 * </blockquote>
 *
 * <p>Unlike the other three analyses, the aliasing pipeline is
 * <em>constraint-based</em> (graph + chaotic iteration) rather than
 * denotational — the paper explicitly chooses this representation for
 * efficiency. The {@link fr.univreunion.bcterm.denotational} skeleton is
 * therefore <em>not</em> instantiated here; aliasing is the one exception.
 */
public final class AliasingAnalysis {
    // TODO Phase 3 — Nikolić-Spoto ICTAC 2012.
    private AliasingAnalysis() {}
}
