package fr.univreunion.bcterm.analysis.pathlength;

import java.util.ArrayList;
import java.util.List;

import apron.ApronException;
import apron.Environment;
import apron.Lincons1;

/**
 * {@code makescope^PL_{n_callee,p}} — translates argument stack positions into
 * the callee's local-variable scope.
 *
 * <p>Def 43 of Spoto-Mesnard-Payet TOPLAS 2010, p.34. After {@link ArgsPL} and
 * {@link SelectPL} have aligned the argument path lengths, {@code makescope^PL}
 * maps them into the callee's formal-parameter locals:
 * <pre>
 *   makescope^PL_{n_callee,p} = { s̃^i = l̄^i | 0 ≤ i ≤ p }
 * </pre>
 * This sets up the callee's local-variable frame so that {@code l_0} (this)
 * and {@code l_1,…,l_p} (arguments) carry the correct path-length bounds.
 */
public final class MakescopePL {

    private MakescopePL() {}

    /**
     * Generates {@code makescope^PL_{nCallee,p}}.
     *
     * <p>Input is over {@code p+1} stack elements (the argument frame from
     * {@link SelectPL}).  Output is over {@code nCallee} locals (the callee's
     * initial frame with empty stack).
     *
     * @param nCallee number of callee locals (≥ p+1; excess are initialised to 0)
     * @param p       number of non-receiver arguments
     * @return polyhedron mapping input stack positions to callee locals
     */
    public static PLPolyhedron of(int nCallee, int p) {
        int mIn = p + 1;
        int mOut = 0;  // callee starts with empty stack
        try {
            Environment env = PLPolyhedron.buildEnv(0, mIn, nCallee, mOut);
            List<Lincons1> cs = new ArrayList<Lincons1>();

            // lo_i = si_i for 0 <= i <= p  (copy arguments into locals)
            for (int i = 0; i <= p; i++) {
                cs.add(Unchanged.makeEq(env, PLPolyhedron.lo(i), PLPolyhedron.si(i)));
            }

            // Remaining callee locals (indices p+1..nCallee-1) initialised to 0
            for (int j = p + 1; j < nCallee; j++) {
                Environment fullEnv = env;
                Lincons1 loZeroGe = makeLocalZero(fullEnv, j, true);
                Lincons1 loZeroLe = makeLocalZero(fullEnv, j, false);
                cs.add(loZeroGe);
                cs.add(loZeroLe);
            }

            // Non-negativity for input stack
            for (int k = 0; k < mIn; k++) cs.add(Unchanged.makeNonneg(env, PLPolyhedron.si(k)));

            return PLPolyhedron.of(0, mIn, nCallee, mOut, cs.toArray(new Lincons1[0]));
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    private static Lincons1 makeLocalZero(Environment env, int j, boolean ge) throws ApronException {
        int coeff = ge ? 1 : -1;
        apron.Linexpr1 expr = new apron.Linexpr1(env,
                new apron.Linterm1[]{new apron.Linterm1(PLPolyhedron.lo(j), new apron.MpqScalar(coeff))},
                new apron.MpqScalar(0));
        return new Lincons1(Lincons1.SUPEQ, expr);
    }
}
