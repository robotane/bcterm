package fr.univreunion.bcterm.analysis.cyclicity;

/**
 * NC_τ — the abstract domain of provably-non-cyclic variable sets.
 *
 * <p>Def 11 of Rossignoli &amp; Spoto VMCAI 2006, p.101:
 * <blockquote>
 *   NC_τ = ℘({v ∈ dom(τ) | τ(v) is a reference type that can be cyclic})
 * </blockquote>
 *
 * <p>The Galois insertion of §5 makes NC_τ non-redundant; the join is set
 * intersection (more variables non-cyclic = more precise).
 */
public final class NC {
    // TODO Phase 2 — Rossignoli-Spoto VMCAI 2006, Def 11.
    private NC() {}
}
