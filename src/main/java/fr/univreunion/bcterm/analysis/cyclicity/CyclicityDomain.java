package fr.univreunion.bcterm.analysis.cyclicity;

import java.util.Set;

import fr.univreunion.bcterm.denotational.DenotationalDomain;

/**
 * {@link DenotationalDomain} for non-cyclicity analysis.
 *
 * <p>Rossignoli &amp; Spoto VMCAI 2006 §5 (Def 11, Proposition 1):
 * <ul>
 *   <li>Ordered by ⊇ (inverse set-inclusion): {@code a ⊑ b} iff {@code b ⊆ a}.</li>
 *   <li>⊥ = dom(τ) — all variables claimed non-cyclic, i.e. no information yet.</li>
 *   <li>⊔ = ∩ — join of two branches keeps what both agree to be non-cyclic.</li>
 * </ul>
 *
 * <p>The BDD representation of §7 is an implementation detail not required here.
 */
public final class CyclicityDomain implements DenotationalDomain<NC> {

    private final NC bottom;

    /**
     * @param outputVars dom(τ_output) — the output-scope variable names;
     *                   used as ⊥ (the most imprecise element, claiming all
     *                   output variables non-cyclic with no evidence).
     */
    public CyclicityDomain(Set<String> outputVars) {
        this.bottom = NC.of(outputVars);
    }

    /** ⊥ = dom(τ_output). Def 11, Rossignoli &amp; Spoto VMCAI 2006. */
    @Override
    public NC bottom() { return bottom; }

    /**
     * {@code a ⊑ b} iff {@code b ⊆ a} (inverse set-inclusion).
     * A larger set is lower in the order (less precise).
     */
    @Override
    public boolean leq(NC a, NC b) {
        return a.getVars().containsAll(b.getVars());
    }

    /** ⊔ = ∩. Def 11, Rossignoli &amp; Spoto VMCAI 2006. */
    @Override
    public NC lub(NC a, NC b) { return a.intersect(b); }
}
