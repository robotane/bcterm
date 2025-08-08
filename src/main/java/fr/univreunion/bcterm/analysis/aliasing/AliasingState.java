package fr.univreunion.bcterm.analysis.aliasing;

/**
 * Aliasing state {@code A_τ = ⟨A_0, …, A_{|τ|-1}⟩}.
 *
 * <p>Def 10 of Nikolić &amp; Spoto ICTAC 2012, p.79:
 * <blockquote>
 *   An aliasing state for τ is a tuple {@code ⟨A_0, …, A_{|τ|-1}⟩} where
 *   each {@code A_i ⊆ 𝔼_τ} is the set of expressions definitely aliased to
 *   variable {@code v_i} at the program point. Variables are indexed
 *   uniformly: locals first, then stack slots, in the order fixed by τ.
 * </blockquote>
 */
public final class AliasingState {
    // TODO Phase 3 — Nikolić-Spoto ICTAC 2012, Def 10.
    private AliasingState() {}
}
