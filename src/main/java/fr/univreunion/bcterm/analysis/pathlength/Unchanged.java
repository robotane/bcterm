package fr.univreunion.bcterm.analysis.pathlength;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import apron.Abstract1;
import apron.ApronException;
import apron.Environment;
import apron.Lincons1;
import apron.Linexpr1;
import apron.Linterm1;
import apron.MpqScalar;

import fr.univreunion.bcterm.analysis.aliasing.AliasExpression;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;

/**
 * Unchanged constraint set — for every variable {@code v} not modified by the
 * current instruction, adds {@code v^o = v^i} plus non-negativity and definite-
 * aliasing equalities.
 *
 * <p>Def 36 of Spoto-Mesnard-Payet TOPLAS 2010, p.31:
 * <pre>
 *   unchanged(L, S) ≜
 *     { l_j^o = l_j^i | j ∉ L }
 *   ∧ { s_k^o = s_k^i | k ∉ S, k &lt; min(m_in, m_out) }
 *   ∧ { l_j^i ≥ 0 | all j }
 *   ∧ { s_k^i ≥ 0 | all k }
 *   ∧ { l_j^i = l_k^i | l_j and l_k are definitely aliased }
 * </pre>
 *
 * <p>The aliasing constraints from the last bullet are provided by
 * {@link AliasingState} (Nikolić &amp; Spoto ICTAC 2012); they express that two
 * variables pointing to the same heap cell have equal path lengths.
 */
public final class Unchanged {

    private Unchanged() {}

    /**
     * Generates the {@code unchanged(L, S)} polyhedron.
     *
     * @param n         number of local variables (same in input and output)
     * @param mIn       input stack size
     * @param mOut      output stack size
     * @param modLocals set L — indices of modified output locals (excluded from identity)
     * @param modStack  set S — indices of modified output stack positions (excluded from identity)
     * @param aliases   current aliasing state; {@code null} means no alias constraints added
     */
    public static PLPolyhedron of(int n, int mIn, int mOut,
                                   Set<Integer> modLocals, Set<Integer> modStack,
                                   AliasingState aliases) {
        try {
            Environment env = PLPolyhedron.buildEnv(n, mIn, n, mOut);
            List<Lincons1> cs = new ArrayList<Lincons1>();

            // Identity constraints for unchanged locals: lo_j = li_j
            for (int j = 0; j < n; j++) {
                if (!modLocals.contains(j)) {
                    cs.add(makeEq(env, PLPolyhedron.lo(j), PLPolyhedron.li(j)));
                }
            }

            // Identity constraints for unchanged stack positions: so_k = si_k
            // Only for k present in both input and output and not in modStack
            int minStack = Math.min(mIn, mOut);
            for (int k = 0; k < minStack; k++) {
                if (!modStack.contains(k)) {
                    cs.add(makeEq(env, PLPolyhedron.so(k), PLPolyhedron.si(k)));
                }
            }

            // Non-negativity: li_j >= 0
            for (int j = 0; j < n; j++) {
                cs.add(makeNonneg(env, PLPolyhedron.li(j)));
            }
            // Non-negativity: si_k >= 0
            for (int k = 0; k < mIn; k++) {
                cs.add(makeNonneg(env, PLPolyhedron.si(k)));
            }

            // Aliasing constraints: if l_j and l_k are definitely aliased, li_j = li_k
            if (aliases != null) {
                for (int r1 = 0; r1 < Math.min(n, aliases.size()); r1++) {
                    String v1 = PLPolyhedron.li(r1);
                    for (AliasExpression ae : aliases.getAliases(r1)) {
                        if (ae instanceof AliasExpression.Var) {
                            String name = ((AliasExpression.Var) ae).getName();
                            int r2 = localIndex(name);
                            if (r2 >= 0 && r2 < r1 && r2 < n) {
                                // Only add once per pair (r2 < r1)
                                cs.add(makeEq(env, v1, PLPolyhedron.li(r2)));
                            }
                        }
                    }
                }
            }

            Abstract1 abs = new Abstract1(PLPolyhedron.MGR, env);
            abs = abs.meetCopy(PLPolyhedron.MGR, cs.toArray(new Lincons1[0]));
            return new PLPolyhedron(n, mIn, n, mOut, abs);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Constraint builders
    // =========================================================================

    /** {@code var1 - var2 = 0}, i.e., var1 = var2. */
    static Lincons1 makeEq(Environment env, String var1, String var2) throws ApronException {
        Linexpr1 expr = new Linexpr1(env,
                new Linterm1[]{new Linterm1(var1, new MpqScalar(1)),
                               new Linterm1(var2, new MpqScalar(-1))},
                new MpqScalar(0));
        return new Lincons1(Lincons1.EQ, expr);
    }

    /** {@code var ≥ 0}. */
    static Lincons1 makeNonneg(Environment env, String var) throws ApronException {
        Linexpr1 expr = new Linexpr1(env,
                new Linterm1[]{new Linterm1(var, new MpqScalar(1))},
                new MpqScalar(0));
        return new Lincons1(Lincons1.SUPEQ, expr);
    }

    /** {@code coeff1*var1 + coeff2*var2 + cst ≥ 0}. */
    static Lincons1 makeLinear(Environment env,
                                String var1, int coeff1,
                                String var2, int coeff2,
                                int cst) throws ApronException {
        Linexpr1 expr = new Linexpr1(env,
                new Linterm1[]{new Linterm1(var1, new MpqScalar(coeff1)),
                               new Linterm1(var2, new MpqScalar(coeff2))},
                new MpqScalar(cst));
        return new Lincons1(Lincons1.SUPEQ, expr);
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    /**
     * Maps a variable name of the form {@code "l" + j} to local index j.
     * Returns -1 if the name is not of this form (e.g., stack variable "s0").
     */
    private static int localIndex(String name) {
        if (name.length() < 2 || name.charAt(0) != 'l') return -1;
        try { return Integer.parseInt(name.substring(1)); }
        catch (NumberFormatException e) { return -1; }
    }
}
