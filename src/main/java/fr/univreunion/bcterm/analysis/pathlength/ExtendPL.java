package fr.univreunion.bcterm.analysis.pathlength;

/**
 * {@code extend^PL} — extends the caller's polyhedron with the callee's
 * effect on heap-reachable values.
 *
 * <p>Def 44 of Spoto-Mesnard-Payet TOPLAS 2010, pp.34-36. One of the two
 * most intricate definitions in the paper (the other being {@code putfield}
 * in Def 37). Tracks four auxiliary relations explicitly:
 * <ul>
 *   <li>US — variables unchanged by the call (kept as identities);</li>
 *   <li>MSA — variables aliased to a side-effect target via the callee
 *       (must be over-approximated);</li>
 *   <li>UL — preserved length information for variables not reachable from
 *       the call;</li>
 *   <li>MLA — preserved length info for variables aliased to preserved
 *       references.</li>
 * </ul>
 *
 * <p>BCTerm's legacy implementation lacked the US/MSA/UL/MLA breakdown,
 * which is precisely what made the Sharing {@code main_cycle} example
 * "TERMINATES" instead of "UNKNOWN". Phase 4 fixes this.
 */
public final class ExtendPL {
    // TODO Phase 4 — Spoto-Mesnard-Payet TOPLAS 2010, Def 44.
    private ExtendPL() {}
}
