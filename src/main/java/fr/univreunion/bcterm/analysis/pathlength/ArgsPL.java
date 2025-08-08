package fr.univreunion.bcterm.analysis.pathlength;

/**
 * {@code args^PL} — the call-site assembly that copies the actuals on the
 * stack into the formal-parameter slot encoding expected by the callee.
 *
 * <p>Component of the call denotation of Def 43 of Spoto-Mesnard-Payet
 * TOPLAS 2010, p.34:
 * <pre>
 *   call^PL = args^PL ;^PL select^PL ;^PL makescope^PL
 * </pre>
 * See also {@link SelectPL}, {@link MakescopePL}, {@link ExtendPL}.
 */
public final class ArgsPL {
    // TODO Phase 4 — Spoto-Mesnard-Payet TOPLAS 2010, Def 43.
    private ArgsPL() {}
}
