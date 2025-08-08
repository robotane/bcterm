package fr.univreunion.bcterm.denotational;

/**
 * Algebraic structure of an abstract domain D.
 *
 * <p>Each of the four analyses (sharing, cyclicity, aliasing, path-length)
 * instantiates this for its own carrier. The required operations are the same
 * across all four papers:
 * <ul>
 *   <li>{@link #bottom()} — neutral element ⊥, used as the starting point of
 *       fixpoint iteration over interpretations.</li>
 *   <li>{@link #leq(Object, Object)} — pre-order ≤ on D (a partial order
 *       modulo equivalence).</li>
 *   <li>{@link #lub(Object, Object)} — least upper bound ⊔, used to merge
 *       branches.</li>
 * </ul>
 *
 * <p>References:
 * <ul>
 *   <li>Secci &amp; Spoto SAS 2005 §2 Preliminaries — Galois insertion and
 *       lattice background.</li>
 *   <li>Rossignoli &amp; Spoto VMCAI 2006 §3 Preliminaries — same.</li>
 *   <li>Spoto-Mesnard-Payet TOPLAS 2010 Def 13 — concrete/abstract domains for
 *       bytecode analyses.</li>
 * </ul>
 */
public interface DenotationalDomain<D> {

    /** Neutral element ⊥. */
    D bottom();

    /** Pre-order: returns {@code true} when {@code a ≤ b}. */
    boolean leq(D a, D b);

    /** Least upper bound {@code a ⊔ b}. */
    D lub(D a, D b);
}
