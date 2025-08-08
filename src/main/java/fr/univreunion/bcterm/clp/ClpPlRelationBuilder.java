package fr.univreunion.bcterm.clp;

/**
 * Builds the family of CLP(PL) relations (one per block of each method)
 * that {@link ClpPlExporter} renders as Prolog source.
 *
 * <p>Per §7 of Spoto-Mesnard-Payet TOPLAS 2010, the relations encode the
 * input-output behaviour of each block as a constraint over polyhedra
 * variables. Phase 5 wires the path-length solution into clause emission.
 */
public final class ClpPlRelationBuilder {
    // TODO Phase 5 — Spoto-Mesnard-Payet TOPLAS 2010 §7.
    private ClpPlRelationBuilder() {}
}
