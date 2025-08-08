package fr.univreunion.bcterm.analysis.cyclicity;

import fr.univreunion.bcterm.denotational.DenotationalDomain;

/**
 * {@link DenotationalDomain} instance for non-cyclicity analysis.
 *
 * <p>Rossignoli &amp; Spoto VMCAI 2006 §5: lub = intersection, ⊥ = full set
 * of variables (everything provably non-cyclic), ⊑ = ⊇. The Boolean
 * representation of §7 (BDDs) is an implementation detail not required to
 * achieve fidelity to the abstract domain.
 */
public final class CyclicityDomain implements DenotationalDomain<NC> {
    // TODO Phase 2.

    @Override
    public NC bottom() {
        throw new UnsupportedOperationException("Phase 2 not yet implemented");
    }

    @Override
    public boolean leq(NC a, NC b) {
        throw new UnsupportedOperationException("Phase 2 not yet implemented");
    }

    @Override
    public NC lub(NC a, NC b) {
        throw new UnsupportedOperationException("Phase 2 not yet implemented");
    }
}
