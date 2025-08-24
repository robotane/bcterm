package fr.univreunion.bcterm.analysis.pathlength;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import apron.ApronException;
import apron.Environment;
import apron.Lincons1;

/**
 * {@code select^PL_{n,p}} — identity transfer for the {@code p+1} argument
 * stack positions used in dynamic dispatch selection.
 *
 * <p>Def 43 of Spoto-Mesnard-Payet TOPLAS 2010, p.34. In the path-length domain,
 * {@code select^PL} is simply the identity on the argument variables:
 * {@code s̄^i = s̃^i} for {@code 0 ≤ i ≤ p}.
 *
 * <p>This corresponds to {@code unchanged({}, {})} restricted to a stack of
 * depth {@code p+1} (the argument frame produced by {@link ArgsPL}).
 */
public final class SelectPL {

    private SelectPL() {}

    /**
     * Generates {@code select^PL_{n,p}}.
     *
     * @param n number of caller locals
     * @param p number of non-receiver arguments (callee takes {@code p+1} args)
     * @return identity polyhedron over {li*, si0..si_p, lo*, so0..so_p}
     */
    public static PLPolyhedron of(int n, int p) {
        int m = p + 1;
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m);
            List<Lincons1> cs = new ArrayList<Lincons1>();

            // Identity on all stack positions
            for (int k = 0; k < m; k++) {
                cs.add(Unchanged.makeEq(env, PLPolyhedron.so(k), PLPolyhedron.si(k)));
            }
            // Identity on all locals
            for (int j = 0; j < n; j++) {
                cs.add(Unchanged.makeEq(env, PLPolyhedron.lo(j), PLPolyhedron.li(j)));
            }
            // Non-negativity
            for (int j = 0; j < n; j++) cs.add(Unchanged.makeNonneg(env, PLPolyhedron.li(j)));
            for (int k = 0; k < m;  k++) cs.add(Unchanged.makeNonneg(env, PLPolyhedron.si(k)));

            return PLPolyhedron.of(n, m, n, m, cs.toArray(new Lincons1[0]));
        } catch (ApronException e) { throw new RuntimeException(e); }
    }
}
