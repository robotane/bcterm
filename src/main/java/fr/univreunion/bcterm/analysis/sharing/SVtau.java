package fr.univreunion.bcterm.analysis.sharing;

/**
 * SV_τ — the set of variable pairs {@code {v, w}} that can possibly share at
 * run-time given the static types in {@code τ}.
 *
 * <p>Def 16 of Secci &amp; Spoto SAS 2005, p.9:
 * <blockquote>
 *   SV_τ = { {v, w} | v, w ∈ dom(τ) ∧ τ(v), τ(w) are reference types ∧
 *           the type hierarchy admits a common reachable object }
 * </blockquote>
 *
 * <p>SV_τ is used to prune {@link Sh} after every operation: a pair
 * {@code {v, w}} that lies outside SV_τ is statically impossible regardless
 * of how the program evolves. The current
 * {@link fr.univreunion.bcterm.analysis.typing.TypeAnalysis#canShare} is the
 * coarse approximation used in Phase 0; Phase 1 will refine it with the
 * class hierarchy.
 */
public final class SVtau {
    // TODO Phase 1 — Secci-Spoto SAS 2005, Def 16.
    private SVtau() {}
}
