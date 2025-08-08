package fr.univreunion.bcterm.analysis.pathlength;

/**
 * Path-length polyhedron {@code 𝕡𝕝_{l_i, s_i → l_o, s_o}} relating input and
 * output integer variables (one per heap variable, encoding the length of
 * the longest path of pointers reachable from it).
 *
 * <p>Def 29 of Spoto-Mesnard-Payet TOPLAS 2010, p.30:
 * <blockquote>
 *   {@code 𝕡𝕝_{l_i,s_i → l_o,s_o}} is the set of closed convex polyhedra
 *   over the variables {@code l_1^i, …, l_n^i, s_1^i, …, s_m^i,
 *   l_1^o, …, l_n^o, s_1^o, …, s_m^o} built from constraints of the form
 *   {@code α_1 v_1 + … + α_k v_k ≤ β}.
 * </blockquote>
 *
 * <p>Phase 4 implementation: backed by Apron's
 * {@code Polka} convex polyhedron domain (the user-selected polyhedra
 * library, see pom.xml comment). Widening uses Bagnara et al. 2005.
 */
public final class PLPolyhedron {
    // TODO Phase 4 — Spoto-Mesnard-Payet TOPLAS 2010, Def 29.
    private PLPolyhedron() {}
}
