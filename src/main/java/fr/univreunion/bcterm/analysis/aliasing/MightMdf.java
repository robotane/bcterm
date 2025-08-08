package fr.univreunion.bcterm.analysis.aliasing;

/**
 * Predicate {@code mightMdf(f, target)} — true iff a call to {@code target}
 * might destructively update field {@code f}.
 *
 * <p>Def 9 of Nikolić &amp; Spoto ICTAC 2012, p.79. Lifted from the
 * sharing/cyclicity preliminaries; used by {@link CanBeAffected}.
 */
public final class MightMdf {
    // TODO Phase 3 — Nikolić-Spoto ICTAC 2012, Def 9.
    private MightMdf() {}
}
