package fr.univreunion.bcterm.denotational;

/**
 * Least fixpoint of an interpretation transformer T : I → I.
 *
 * <p>The compositional analyses in the four reference papers all reach their
 * result by iterating from the bottom interpretation:
 * <pre>
 *   I_0 = ⊥                            (every method ↦ ⊥)
 *   I_{n+1} = T(I_n)
 *   lfp(T) = least fixpoint with I_n ⊑ I_{n+1}
 * </pre>
 *
 * <p>The transformer {@code T} re-evaluates each method body in the current
 * interpretation, plugging in {@code I_n} for recursive calls; this is the
 * standard "interpretation plugging" pattern from logic programming reused
 * across the Spoto et al. family of analyses (Secci &amp; Spoto SAS 2005 §5
 * end; Rossignoli &amp; Spoto VMCAI 2006 §6; Spoto-Mesnard-Payet TOPLAS 2010
 * §6).
 *
 * <p>For path-length the analysis additionally widens after a few iterations
 * (Bagnara et al. 2005); the {@link DenotationalDomain#lub} used in iteration
 * is therefore replaced by a widening operator for that particular domain.
 * Phase 4 will introduce a dedicated {@code Widening<D>} hook; Phase 0 keeps
 * the interface narrow.
 *
 * @param <D> abstract domain carrier
 */
public interface InterpretationFixpoint<D> {

    /**
     * Computes the least fixpoint of the bottom-up transformer over the
     * domain {@code dom}.
     */
    Interpretation<D> lfp(DenotationalDomain<D> dom);
}
