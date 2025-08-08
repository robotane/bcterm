package fr.univreunion.bcterm.analysis.pathlength;

/**
 * {@code select^PL} — dynamic dispatch component of the call assembly.
 * Picks the receiver class κ from {@code {κ_1, …, κ_n}} (the set returned by
 * the bytecode {@code call κ_1.m, …, κ_n.m}) for which the method body is
 * looked up.
 *
 * <p>Def 43 of Spoto-Mesnard-Payet TOPLAS 2010, p.34.
 */
public final class SelectPL {
    // TODO Phase 4 — Spoto-Mesnard-Payet TOPLAS 2010, Def 43.
    private SelectPL() {}
}
