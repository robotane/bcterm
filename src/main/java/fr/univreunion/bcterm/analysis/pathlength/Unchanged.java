package fr.univreunion.bcterm.analysis.pathlength;

/**
 * Unchanged constraint — for every variable {@code v} not modified by the
 * current instruction, append {@code v^o = v^i} to the polyhedron.
 *
 * <p>Def 36 of Spoto-Mesnard-Payet TOPLAS 2010, p.31. Crucial for
 * compositionality: without it, path-length information would not survive
 * across instructions that leave most variables alone (e.g. {@code load},
 * {@code dup}).
 */
public final class Unchanged {
    // TODO Phase 4 — Spoto-Mesnard-Payet TOPLAS 2010, Def 36.
    private Unchanged() {}
}
