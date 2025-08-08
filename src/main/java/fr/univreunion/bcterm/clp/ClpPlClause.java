package fr.univreunion.bcterm.clp;

/**
 * A single CLP(PL) clause emitted by {@link ClpPlExporter}.
 *
 * <p>Per Def 53 of Spoto-Mesnard-Payet TOPLAS 2010, p.43, each clause has the
 * form {@code H :- C, B_1, …, B_k} where {@code C} is a linear constraint
 * over path-length variables and the {@code B_i} are calls to other block
 * predicates. The Phase 5 representation will hold the head atom, the
 * constraint list, and the body atoms separately.
 */
public final class ClpPlClause {
    // TODO Phase 5 — Spoto-Mesnard-Payet TOPLAS 2010, Def 53.
    private ClpPlClause() {}
}
