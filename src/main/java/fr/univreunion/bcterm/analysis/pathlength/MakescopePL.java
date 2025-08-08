package fr.univreunion.bcterm.analysis.pathlength;

/**
 * {@code makescope^PL} — sets up the callee's scope from the call site.
 * Translates the actuals from stack positions {@code s_{top-p}, …, s_top}
 * into the formal parameter slots {@code l_0, …, l_p} (with {@code l_0}
 * holding {@code this}).
 *
 * <p>Def 43 of Spoto-Mesnard-Payet TOPLAS 2010, p.34. Mirrors the
 * call-handling pattern of the sharing and cyclicity papers (see
 * {@link fr.univreunion.bcterm.analysis.sharing.SharingDenotation}).
 */
public final class MakescopePL {
    // TODO Phase 4 — Spoto-Mesnard-Payet TOPLAS 2010, Def 43.
    private MakescopePL() {}
}
