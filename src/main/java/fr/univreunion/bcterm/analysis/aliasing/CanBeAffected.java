package fr.univreunion.bcterm.analysis.aliasing;

/**
 * Predicate {@code canBeAffected(E)} — true iff expression {@code E} may
 * change its value across a method invocation.
 *
 * <p>Def 8 of Nikolić &amp; Spoto ICTAC 2012, p.79. Used by arc rule #18
 * (Fig 5) when assembling the post-call alias set: an expression that
 * <em>cannot</em> be affected by the call survives unchanged through the
 * 2-1 arc; everything else is dropped.
 */
public final class CanBeAffected {
    // TODO Phase 3 — Nikolić-Spoto ICTAC 2012, Def 8.
    private CanBeAffected() {}
}
