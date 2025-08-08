package fr.univreunion.bcterm.analysis.sharing;

import fr.univreunion.bcterm.denotational.DenotationalDomain;

/**
 * {@link DenotationalDomain} for pair-sharing analysis.
 *
 * <p>Secci &amp; Spoto SAS 2005 §4: Sh_τ is a complete lattice ordered by ⊆;
 * ⊥ = ∅ (Proposition 20 — bottom of the Galois insertion); ⊔ = ∪ followed
 * by pruning against SV_τ to keep results inside Sh_τ.
 *
 * <p>The Galois insertion property (Proposition 20) is proved in [14]; the
 * analysis correctness follows from Proposition 32 in §5.3.
 */
public final class SharingDomain implements DenotationalDomain<Sh> {

    private final SVtau sv;

    /**
     * Creates a domain for the given static variable filter SV_τ.
     * The SVtau is fixed for a given program point / method scope.
     */
    public SharingDomain(SVtau sv) {
        this.sv = sv;
    }

    /** ⊥ = ∅. Def 18, Proposition 20 of Secci &amp; Spoto SAS 2005. */
    @Override
    public Sh bottom() {
        return Sh.empty();
    }

    /** ⊑ = ⊆. Def 18 ordered by set inclusion. */
    @Override
    public boolean leq(Sh a, Sh b) {
        return b.getPairs().containsAll(a.getPairs());
    }

    /** ⊔ = ∪ pruned against SV_τ. §4 of Secci &amp; Spoto SAS 2005. */
    @Override
    public Sh lub(Sh a, Sh b) {
        return a.union(b).prune(sv);
    }
}
