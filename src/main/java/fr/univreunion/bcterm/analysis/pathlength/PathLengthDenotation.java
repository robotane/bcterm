package fr.univreunion.bcterm.analysis.pathlength;

/**
 * Per-instruction abstract denotations for path-length analysis.
 *
 * <p>Def 37 of Spoto-Mesnard-Payet TOPLAS 2010, p.31: one polyhedron-valued
 * transfer function per bytecode in the subset of Def 1. For example
 * (paraphrased from the paper):
 * <pre>
 *   load i :   l_i^i ≥ 0 ∧ s_{|s|}^o = l_i^i ∧ unchanged(rest)
 *   getfield: s_{top-1}^o ≤ s_top^i − 1                 (when target non-null)
 *   add :    s_{|s|-1}^o ≥ s_{|s|-1}^i + s_{|s|}^i      (loose: path-length
 *                                                        is not a real norm)
 * </pre>
 *
 * <p>The destructive {@code putfield} entry of Def 37 is one of the two most
 * intricate definitions in the paper (the other is {@code extend^PL} of
 * Def 44 — see {@link ExtendPL}).
 */
public final class PathLengthDenotation {
    // TODO Phase 4 — Spoto-Mesnard-Payet TOPLAS 2010, Def 37.
    private PathLengthDenotation() {}
}
