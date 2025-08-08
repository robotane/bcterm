package fr.univreunion.bcterm.analysis.aliasing;

/**
 * Aliasing expression {@code E ∈ 𝔼_τ}.
 *
 * <p>Def 4 of Nikolić &amp; Spoto ICTAC 2012, p.78:
 * <blockquote>
 *   The set of aliasing expressions {@code 𝔼_τ} contains local variables
 *   {@code l_i}, stack slots {@code s_j}, field accesses {@code E.f}, and
 *   method-call results {@code E.m(E_1, …, E_n)}. Their height is bounded
 *   by a constant to keep {@code 𝔼_τ} finite (cf. §3 end).
 * </blockquote>
 *
 * <p>Concrete subtypes: {@code Local}, {@code Stack}, {@code FieldAccess},
 * {@code MethodResult} (to be added in Phase 3 along with the height bound).
 */
public abstract class AliasExpression {
    // TODO Phase 3 — Nikolić-Spoto ICTAC 2012, Def 4.
}
