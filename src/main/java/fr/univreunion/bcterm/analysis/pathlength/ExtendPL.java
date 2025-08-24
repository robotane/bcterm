package fr.univreunion.bcterm.analysis.pathlength;

/**
 * {@code extend^PL} — extends the caller's polyhedron with the callee's
 * effect on heap-reachable values.
 *
 * <p>Def 44 of Spoto-Mesnard-Payet TOPLAS 2010, pp.34-36. One of the two
 * most intricate definitions in the paper (the other being {@code putfield}
 * in Def 37). Tracks four auxiliary relations explicitly:
 * <ul>
 *   <li><b>US</b> — variables unchanged by the call (kept as identities);</li>
 *   <li><b>MSA</b> — variables aliased to a side-effect target via the callee
 *       (must be over-approximated);</li>
 *   <li><b>UL</b> — preserved length information for variables not reachable
 *       from the call;</li>
 *   <li><b>MLA</b> — preserved length info for variables aliased to preserved
 *       references.</li>
 * </ul>
 *
 * <p>BCTerm's legacy implementation lacked the US/MSA/UL/MLA breakdown,
 * which is precisely what made the Sharing {@code main_cycle} example
 * "TERMINATES" instead of "UNKNOWN". Phase 4 fixes this via this class.
 *
 * <p><b>Phase 4 implementation status:</b> the US/MSA/UL/MLA decomposition
 * is the most complex part of the paper and requires precise aliasing
 * information at the call site.  The {@link #of} method currently throws
 * {@link UnsupportedOperationException}; it will be filled in once the
 * instruction-level denotations and fixpoint machinery are validated.
 */
public final class ExtendPL {

    private ExtendPL() {}

    /**
     * Computes {@code extend^PL} from the callee's denotation and the
     * aliasing state at the call site.
     *
     * @param callerN    caller's local count
     * @param callerM    caller's stack depth at the call site
     * @param p          number of non-receiver arguments
     * @param calleeBody the callee's path-length denotation
     * @throws UnsupportedOperationException until fully implemented
     */
    public static PLPolyhedron of(int callerN, int callerM, int p,
                                   PLPolyhedron calleeBody) {
        throw new UnsupportedOperationException(
                "ExtendPL (Def 44 TOPLAS 2010) not yet implemented — Phase 4 WIP");
    }
}
