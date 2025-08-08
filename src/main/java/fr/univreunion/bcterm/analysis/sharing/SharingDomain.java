package fr.univreunion.bcterm.analysis.sharing;

import fr.univreunion.bcterm.denotational.DenotationalDomain;

/**
 * {@link DenotationalDomain} instance for sharing analysis.
 *
 * <p>Secci &amp; Spoto SAS 2005 §4: {@code Sh_τ} is shown to be a complete
 * lattice with set union as lub and ∅ as bottom; the abstract semantics in
 * §5 is correct w.r.t. the concrete semantics via the Galois insertion
 * proved in §4.
 */
public final class SharingDomain implements DenotationalDomain<Sh> {
    // TODO Phase 1 — Secci-Spoto SAS 2005.

    @Override
    public Sh bottom() {
        throw new UnsupportedOperationException("Phase 1 not yet implemented");
    }

    @Override
    public boolean leq(Sh a, Sh b) {
        throw new UnsupportedOperationException("Phase 1 not yet implemented");
    }

    @Override
    public Sh lub(Sh a, Sh b) {
        throw new UnsupportedOperationException("Phase 1 not yet implemented");
    }
}
