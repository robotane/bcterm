package fr.univreunion.bcterm.analysis.cyclicity;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import fr.univreunion.bcterm.analysis.sharing.Sh;
import fr.univreunion.bcterm.denotational.AbstractDenotation;
import fr.univreunion.bcterm.denotational.Interpretation;

/**
 * Per-instruction abstract denotations for non-cyclicity analysis.
 *
 * <p>Fig 4 (expressions) and Fig 5 (commands) of Rossignoli &amp; Spoto
 * VMCAI 2006, pp.103-104. Each construct maps {@code NC_τ → NC_τ} (commands)
 * or {@code NC_τ → NC_{τ+res}} (expressions, which introduce variable
 * {@code res}).
 *
 * <p>The SE side-effect set in call and field-assign denotations requires
 * preliminary sharing information (§6, reference [8] = Secci &amp; Spoto
 * SAS 2005). Callers pass the {@link Sh} element at the relevant program
 * point; this class does not recompute sharing.
 *
 * <p>All methods are pure factories: they return {@link AbstractDenotation}
 * lambdas and carry no mutable state.
 */
public final class CyclicityDenotation {

    private CyclicityDenotation() {}

    // =========================================================================
    // Expression denotations — NCE_τ^I[[exp]] : NC_τ → NC_{τ+res}  (Fig 4)
    // =========================================================================

    /**
     * NCE[null κ](nc) = nc ∪ {res}.
     *
     * <p>null is always non-cyclic (no location to cycle through). Fig 4.
     */
    public static AbstractDenotation<NC> nceNull(final String res) {
        return nc -> nc.withVar(res);
    }

    /**
     * NCE[new κ](nc) = nc ∪ {res}.
     *
     * <p>A freshly allocated object contains no back-pointers. Fig 4.
     */
    public static AbstractDenotation<NC> nceNew(final String res) {
        return nc -> nc.withVar(res);
    }

    /**
     * NCE[v](nc) = NCE[(κ)v](nc).
     *
     * <p>nc ∪ {res} if v ∈ nc, else nc. The result is non-cyclic iff v is. Fig 4.
     */
    public static AbstractDenotation<NC> nceVar(final String v, final String res) {
        return nc -> nc.contains(v) ? nc.withVar(res) : nc;
    }

    /**
     * NCE[v.f](nc): field read denotation. Fig 4.
     *
     * <p>Result is non-cyclic if v is non-cyclic ({@code v ∈ nc}) or the
     * field's static type is non-cyclical (Def 10 check done by caller).
     *
     * @param v                    receiver variable
     * @param res                  result variable name (typically {@code "res"})
     * @param fieldTypeNonCyclical whether F(τ(v))(f) is a non-cyclical class (Def 10)
     */
    public static AbstractDenotation<NC> nceField(final String v, final String res,
                                                    final boolean fieldTypeNonCyclical) {
        return nc -> (nc.contains(v) || fieldTypeNonCyclical) ? nc.withVar(res) : nc;
    }

    /**
     * NCE[v.m(v1,...,vn)](nc): call expression denotation. Fig 4, §6.
     *
     * <pre>
     *   nc† = (nc ∩ {v, v1,...,vn})[v↦this, vi↦wi]
     *   nc'' = ∩{I(κ.m)(nc†) | κ.m can be called here}
     *   SE  = {w ∈ dom(τ) | w shares with some {v,v1,...,vn}} \ NC_τ
     *   result = (nc \ SE) ∪ {res}  if out ∈ nc''
     *            nc \ SE             otherwise
     * </pre>
     *
     * @param v               receiver variable in the caller
     * @param vi              actual parameter variable names (may be empty)
     * @param res             result variable name (typically {@code "res"})
     * @param methodKey       method key suffix, e.g. {@code "foreign()"}
     * @param I               current non-cyclicity interpretation
     * @param receiverClasses κ ≤ τ(v) — concrete classes the receiver may have
     * @param sh              sharing state at this call point (preliminary analysis)
     * @param ncTau           NC_τ — variables with non-cyclical static type
     * @param domTau          dom(τ) — all variables in caller scope
     */
    public static AbstractDenotation<NC> nceCall(
            final String v,
            final List<String> vi,
            final String res,
            final String methodKey,
            final Interpretation<NC> I,
            final List<String> receiverClasses,
            final Sh sh,
            final Set<String> ncTau,
            final Set<String> domTau) {
        return nc -> {
            // pars = {v, v1, ..., vn}
            Set<String> pars = new LinkedHashSet<String>();
            pars.add(v);
            pars.addAll(vi);

            // nc† = (nc ∩ pars)[v↦this, vi↦wi]
            NC ncDagger = nc.intersect(pars);
            ncDagger = ncDagger.renameVar(v, "this");
            for (int k = 0; k < vi.size(); k++) {
                ncDagger = ncDagger.renameVar(vi.get(k), "w" + (k + 1));
            }

            // nc'' = ∩{I(κ.m)(nc†) | κ.m can be called}
            NC ncDDagger = null;
            for (String kappa : receiverClasses) {
                String key = kappa + "." + methodKey;
                AbstractDenotation<NC> den = I.of(key);
                if (den == null) continue;
                NC calleeResult = den.apply(ncDagger);
                ncDDagger = (ncDDagger == null) ? calleeResult : ncDDagger.intersect(calleeResult);
            }
            if (ncDDagger == null) ncDDagger = NC.empty();

            // SE = {w ∈ dom(τ) | w shares with some p ∈ pars} \ NC_τ
            Set<String> se = computeSE(sh, pars, ncTau, domTau);

            // result: (nc \ SE) ∪ {res} if out ∈ nc'', else nc \ SE
            NC base = nc.withoutAll(se);
            return ncDDagger.contains("out") ? base.withVar(res) : base;
        };
    }

    // =========================================================================
    // Command denotations — NCC_τ^I[[com]] : NC_τ → NC_τ  (Fig 5)
    // =========================================================================

    /**
     * NCC[v := exp](nc) = setVar^v(NCE[exp](nc)). Fig 5.
     *
     * <p>setVar^v: if res ∈ nc', then (nc' \ {res}) ∪ {v}; else nc' \ {v}.
     */
    public static AbstractDenotation<NC> nccAssign(final String v,
                                                     final AbstractDenotation<NC> exprDenot) {
        return nc -> setVar(exprDenot.apply(nc), v, "res");
    }

    /**
     * NCC[v.f := exp](nc) = setField^{v,f}(NCE[exp](nc)). Fig 5.
     *
     * <p>setField^{v,f}(nc') =
     * <pre>
     *   nc' \ {res}          if F(τ(v))(f) is non-cyclical
     *                        OR (res ∈ nc' AND res does not share with v)
     *   (nc' \ SE) \ {res}   otherwise
     * </pre>
     * where SE = {w ∈ dom(τ) | w shares with v} \ NC_τ.
     *
     * @param v                    field receiver variable
     * @param f                    field name (informational; cyclicality via next param)
     * @param exprDenot            NCE[exp] — expression denotation introducing {@code res}
     * @param fieldTypeNonCyclical whether F(τ(v))(f) is non-cyclical (Def 10)
     * @param sh                   sharing state after evaluating exp (for SE and sharing check)
     * @param ncTau                NC_τ constant set
     * @param domTau               dom(τ) — all variables in scope
     */
    public static AbstractDenotation<NC> nccFieldAssign(
            final String v,
            final String f,
            final AbstractDenotation<NC> exprDenot,
            final boolean fieldTypeNonCyclical,
            final Sh sh,
            final Set<String> ncTau,
            final Set<String> domTau) {
        return nc -> setField(exprDenot.apply(nc), v, "res",
                              fieldTypeNonCyclical, sh, ncTau, domTau);
    }

    /**
     * NCC[if v=w then com1 else com2](nc). Fig 5.
     *
     * <p>If v ∈ nc or w ∈ nc (one known non-cyclic → both are aliases → both
     * non-cyclic): then-branch gets nc ∪ {v,w}. Result = NCC[com1](...) ∩ NCC[com2](nc).
     */
    public static AbstractDenotation<NC> nccIfVarEqVar(
            final String v,
            final String w,
            final AbstractDenotation<NC> thenDenot,
            final AbstractDenotation<NC> elseDenot) {
        return nc -> {
            NC thenInput = (nc.contains(v) || nc.contains(w))
                    ? nc.withVar(v).withVar(w) : nc;
            return thenDenot.apply(thenInput).intersect(elseDenot.apply(nc));
        };
    }

    /**
     * NCC[if v=null then com1 else com2](nc). Fig 5.
     *
     * <p>then-branch: v is null = non-cyclic → com1 gets nc ∪ {v}.
     * Result = NCC[com1](nc ∪ {v}) ∩ NCC[com2](nc).
     */
    public static AbstractDenotation<NC> nccIfVarEqNull(
            final String v,
            final AbstractDenotation<NC> thenDenot,
            final AbstractDenotation<NC> elseDenot) {
        return nc -> thenDenot.apply(nc.withVar(v)).intersect(elseDenot.apply(nc));
    }

    /**
     * NCC[{}](nc) = nc. Identity denotation for empty body. Fig 5.
     */
    public static AbstractDenotation<NC> nccEmpty() {
        return nc -> nc;
    }

    /**
     * Sequential composition of command denotations (left fold).
     *
     * <p>Corresponds to NCC[{com1;...;comp}] = NCC[comp] ∘ … ∘ NCC[com1]. Fig 5.
     */
    @SafeVarargs
    public static AbstractDenotation<NC> seq(final AbstractDenotation<NC>... steps) {
        return nc -> {
            NC state = nc;
            for (AbstractDenotation<NC> step : steps) {
                state = step.apply(state);
            }
            return state;
        };
    }

    // =========================================================================
    // Private helpers
    // =========================================================================

    /**
     * setVar^v in Fig 5:
     * if res ∈ nc' → (nc' \ {res}) ∪ {v}
     * else         → nc' \ {v}
     */
    private static NC setVar(NC ncPrime, String v, String res) {
        return ncPrime.contains(res)
                ? ncPrime.withoutVar(res).withVar(v)
                : ncPrime.withoutVar(v);
    }

    /**
     * setField^{v,f} in Fig 5 (field name f is implicit in fieldTypeNonCyclical).
     */
    private static NC setField(NC ncPrime, String v, String res,
                                boolean fieldTypeNonCyclical,
                                Sh sh, Set<String> ncTau, Set<String> domTau) {
        boolean resNonCyclic  = ncPrime.contains(res);
        boolean resSharesWithV = sh.contains(res, v) || sh.contains(v, res);

        if (fieldTypeNonCyclical || (resNonCyclic && !resSharesWithV)) {
            return ncPrime.withoutVar(res);
        }
        // SE = {w ∈ dom(τ) | w shares with v} \ NC_τ
        Set<String> vSingleton = Collections.singleton(v);
        Set<String> se = computeSE(sh, vSingleton, ncTau, domTau);
        return ncPrime.withoutAll(se).withoutVar(res);
    }

    /**
     * SE = {w ∈ dom(τ) | ∃p ∈ pars : (p,w) ∈ sh} \ NC_τ.
     *
     * <p>Used by {@link #nceCall} (Fig 4) and {@link #setField} (Fig 5).
     * A variable w is in SE if it shares memory with some actual parameter,
     * meaning the method might introduce cyclicity through w.
     */
    private static Set<String> computeSE(Sh sh, Set<String> pars,
                                          Set<String> ncTau, Set<String> domTau) {
        Set<String> se = new LinkedHashSet<String>();
        for (String w : domTau) {
            for (String p : pars) {
                if (sh.contains(p, w) || sh.contains(w, p)) {
                    se.add(w);
                    break;
                }
            }
        }
        se.removeAll(ncTau);
        return se;
    }
}
