package fr.univreunion.bcterm.analysis.cyclicity;

/**
 * Per-instruction abstract denotations for non-cyclicity analysis.
 *
 * <p>Fig 4 (expressions) and Fig 5 (commands) of Rossignoli &amp; Spoto
 * VMCAI 2006, pp.103-104: each construct mapped to {@code NC_τ → NC_τ}.
 *
 * <p>Call denotation (§6, p.104):
 * <pre>
 *   nc† = (nc ∩ {v, v_i})[v ↦ this, v_i ↦ w_i]
 *   nc'' = ⋂_κ I(κ.m)(nc†)
 *   nc' = SE-step(nc'')
 * </pre>
 * Uses the preliminary sharing analysis to add side-effect information.
 *
 * <p>Bytecode adaptation per
 * {@link fr.univreunion.bcterm.bytecode.BytecodeInstruction}.
 */
public final class CyclicityDenotation {
    // TODO Phase 2 — Rossignoli-Spoto VMCAI 2006 Fig 4, Fig 5.
    private CyclicityDenotation() {}
}
