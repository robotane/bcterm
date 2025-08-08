package fr.univreunion.bcterm.analysis.sharing;

/**
 * Sh_τ — the pair-sharing abstract domain at one program point.
 *
 * <p>Def 18 of Secci &amp; Spoto SAS 2005, p.9: {@code Sh_τ ⊆ ℘(SV_τ)} where
 * {@code SV_τ} is the set of "sharing-relevant" variable pairs filtered by
 * the static type environment τ (see {@link SVtau}, Def 16). Each element
 * of {@code Sh_τ} is a set of unordered pairs {@code {v, w}} representing
 * the may-share relation at that point.
 *
 * <p>Phase 1 implementation: backed by {@code Set<SharingPair>} with
 * ⊑ = ⊆, ⊥ = ∅, ⊔ = ∪ (filtered against SV_τ).
 */
public final class Sh {
    // TODO Phase 1 — Secci-Spoto SAS 2005, Def 18.
    private Sh() {}
}
