package fr.univreunion.bcterm.analysis.sharing;

/**
 * Per-instruction abstract denotations for sharing analysis.
 *
 * <p>Fig 3 (expressions) and Fig 4 (commands) of Secci &amp; Spoto SAS 2005,
 * pp.10-12: each language construct is mapped to a function
 * {@code Sh_τ → Sh_τ}.
 *
 * <p>Call denotation (§5.3, p.13): for a call {@code v := v.m(v_1, …, v_n)},
 * <pre>
 *   sh† = sh|_{pars}[v ↦ this, v_i ↦ w_i]
 *   sh'' = ⋃_κ I(κ.m)(sh†)
 *   sh' = star-closure(sh'')         (Def 28)
 * </pre>
 *
 * <p>Bytecode adaptation per
 * {@link fr.univreunion.bcterm.bytecode.BytecodeInstruction} — the per-paper
 * commands map onto our load/store/getfield/putfield/call subset.
 */
public final class SharingDenotation {
    // TODO Phase 1 — Secci-Spoto SAS 2005 Fig 3, Fig 4, Def 28.
    private SharingDenotation() {}
}
