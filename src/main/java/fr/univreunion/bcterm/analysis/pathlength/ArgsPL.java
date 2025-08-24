package fr.univreunion.bcterm.analysis.pathlength;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import apron.ApronException;
import apron.Environment;
import apron.Lincons1;

/**
 * {@code args^PL_{sq,p}} — copies the top {@code p+1} elements of the caller's
 * stack into output positions {@code 0,…,p}.
 *
 * <p>Def 43 of Spoto-Mesnard-Payet TOPLAS 2010, p.34:
 * <pre>
 *   args^PL_{sq,p} = { s̃^{sq-(p+1)+i} = s̄^i | 0 ≤ i ≤ p }
 * </pre>
 * This transfers the path-length information about the actual arguments (the top
 * {@code p+1} stack positions of the caller) to the formal-parameter slots of
 * the callee.
 *
 * <p>Together with {@link SelectPL} and {@link MakescopePL}, this forms the
 * three-step call assembly of Def 43:
 * <pre>
 *   call^PL = args^PL ;^PL select^PL ;^PL makescope^PL
 * </pre>
 */
public final class ArgsPL {

    private ArgsPL() {}

    /**
     * Generates {@code args^PL_{sq,p}}.
     *
     * @param n  number of caller locals (unchanged)
     * @param sq caller stack depth before the call
     * @param p  number of non-receiver arguments (callee takes {@code p+1} args: this + p)
     * @return polyhedron over {li0..li_{n-1}, si0..si_{sq-1}, lo0..lo_{n-1}, so0..so_{p}}
     */
    public static PLPolyhedron of(int n, int sq, int p) {
        // Output stack has p+1 elements: so0..so_p
        // Input:  n locals + sq stack elements
        // Output: n locals + (p+1) stack elements
        // Constraint: so_i = si_{sq-(p+1)+i} for 0 <= i <= p
        // Locals: unchanged (lo_j = li_j for all j)
        try {
            int mOut = p + 1;
            Environment env = PLPolyhedron.buildEnv(n, sq, n, mOut);
            List<Lincons1> cs = new ArrayList<Lincons1>();

            // Argument transfer: so_i = si_{sq-p-1+i}
            int base = sq - (p + 1);
            for (int i = 0; i <= p; i++) {
                cs.add(Unchanged.makeEq(env, PLPolyhedron.so(i), PLPolyhedron.si(base + i)));
            }

            // Locals unchanged
            for (int j = 0; j < n; j++) {
                cs.add(Unchanged.makeEq(env, PLPolyhedron.lo(j), PLPolyhedron.li(j)));
            }

            // Non-negativity
            for (int j = 0; j < n; j++) cs.add(Unchanged.makeNonneg(env, PLPolyhedron.li(j)));
            for (int k = 0; k < sq;  k++) cs.add(Unchanged.makeNonneg(env, PLPolyhedron.si(k)));

            return PLPolyhedron.of(n, sq, n, mOut, cs.toArray(new Lincons1[0]));
        } catch (ApronException e) { throw new RuntimeException(e); }
    }
}
