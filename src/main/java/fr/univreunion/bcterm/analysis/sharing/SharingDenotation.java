package fr.univreunion.bcterm.analysis.sharing;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import fr.univreunion.bcterm.denotational.AbstractDenotation;
import fr.univreunion.bcterm.denotational.Interpretation;

/**
 * Abstract denotations for pair-sharing analysis: Fig 3 (expressions) and
 * Fig 4 (commands) of Secci &amp; Spoto SAS 2005, pp.10-12.
 *
 * <p>All methods are pure factories: they return {@link AbstractDenotation}
 * lambdas over {@link Sh} and carry no mutable state.
 *
 * <h2>Variable naming</h2>
 * Expression denotations introduce a special result variable {@code "res"}
 * (paper notation: {@code res}).  Command denotations consume it via
 * {@link #setVar} / {@link #setField}. The caller must pass SVtau computed for
 * the appropriate type environment (with or without {@code "res"} as needed).
 *
 * <h2>Call denotation (§5.3, p.12-13)</h2>
 * <pre>
 *   sh† = sh|_{pars}[v↦this, vi↦wi]
 *   sh‡ = ∪_κ I(κ.m)(sh†)[out↦res]
 *   sh^♭ = sh‡ ∪ {(res,p) | (res,res)∈sh‡ ∧ p∈pars ∧ (p,p)∈sh}
 *   SE[v.m(v1,...,vn)](sh) = (sh ∪ sh^♭)^*_{pars}    if (v,v)∈sh
 *                            ∅                          otherwise
 * </pre>
 *
 * <p>Bytecode adaptation: methods with explicit {@code TypeEnvironment}
 * parameters follow Spoto-Mesnard-Payet TOPLAS 2010 §5.2-5.4.
 */
public final class SharingDenotation {

    private SharingDenotation() {}

    // =========================================================================
    // Expression denotations — SE_τ^I[[exp]] : Sh_τ → Sh_{τ+exp}  (Fig 3)
    // Result variable is always "res" (caller uses setVar/setField to bind it).
    // =========================================================================

    /**
     * SE[null κ](sh) = sh.
     *
     * <p>null is bound to res; since null holds no location, res does not
     * share with anything.  Fig 3 of Secci &amp; Spoto SAS 2005.
     */
    public static AbstractDenotation<Sh> seNull() {
        return sh -> sh;
    }

    /**
     * SE[new κ](sh) = sh ∪ {(res,res)}, provided res ∈ SV_{τ+new κ}.
     *
     * <p>A freshly allocated object shares only with itself.
     * Fig 3 of Secci &amp; Spoto SAS 2005.
     *
     * @param res    name of the result variable (typically {@code "res"})
     * @param svPost SV_τ for τ extended with res of type κ
     */
    public static AbstractDenotation<Sh> seNew(final String res, final SVtau svPost) {
        return sh -> {
            if (!svPost.isSharable(res)) return sh;
            return sh.union(Sh.pair(res, res));
        };
    }

    /**
     * SE[v](sh) = SE[(κ)v](sh): copies v's sharing to res.
     *
     * <p>If (v,v) ∈ sh (v is non-null): sh ∪ sh[v↦res] ∪ {(v,res)}.
     * Otherwise: sh (res is null, no new pairs).
     * Fig 3 of Secci &amp; Spoto SAS 2005.
     *
     * @param v  source variable
     * @param res result variable name
     */
    public static AbstractDenotation<Sh> seVar(final String v, final String res) {
        return sh -> {
            if (!sh.contains(v, v)) return sh;
            return sh.union(sh.renameVar(v, res)).union(Sh.pair(v, res));
        };
    }

    /**
     * SE[v.f](sh): accesses field f of receiver v, result in res.
     *
     * <p>If (v,v) ∈ sh: sh ∪ {(v,res)} ∪ (sh[v↦res] ∩ SV_{τ+v.f}).
     * Otherwise: ∅ (null dereference — program point unreachable).
     * Fig 3 of Secci &amp; Spoto SAS 2005.
     *
     * @param v      receiver variable
     * @param res    result variable name
     * @param svPost SV_τ for τ extended with res of the field's type
     */
    public static AbstractDenotation<Sh> seField(final String v, final String res,
                                                  final SVtau svPost) {
        return sh -> {
            if (!sh.contains(v, v)) return Sh.empty();
            Sh shRenamed = sh.renameVar(v, res).prune(svPost);
            return sh.union(Sh.pair(v, res)).union(shRenamed);
        };
    }

    /**
     * SE[v.m(v1,...,vn)](sh): call denotation §5.3, Fig 3 of Secci &amp;
     * Spoto SAS 2005, p.12-13.
     *
     * @param v               receiver variable in the caller
     * @param vi              actual parameter variables in the caller (may be empty)
     * @param res             name for the result variable (typically {@code "res"})
     * @param methodKey       method key used to look up I (format: "ClassName.method(sig)")
     * @param I               current sharing interpretation
     * @param receiverClasses κ ≤ τ(v) — runtime classes of the receiver
     * @param sv              SV_τ for the caller's scope (used for star-closure)
     */
    public static AbstractDenotation<Sh> seCall(
            final String v,
            final List<String> vi,
            final String res,
            final String methodKey,
            final Interpretation<Sh> I,
            final List<String> receiverClasses,
            final SVtau sv) {
        return sh -> {
            if (!sh.contains(v, v)) return Sh.empty();

            // pars = {v, v1, ..., vn}
            Set<String> pars = new LinkedHashSet<String>();
            pars.add(v);
            pars.addAll(vi);

            // sh† = sh|_{pars}[v↦this, vi↦wi]
            Sh shRestricted = sh.restrict(pars);
            // Build rename: v→this, vi[k]→"w"+(k+1)
            java.util.Map<String, String> renameToCallee = new java.util.LinkedHashMap<String, String>();
            renameToCallee.put(v, "this");
            for (int k = 0; k < vi.size(); k++) {
                renameToCallee.put(vi.get(k), "w" + (k + 1));
            }
            Sh shDagger = shRestricted.renameVars(renameToCallee);

            // sh‡ = ∪_{κ≤τ(v)} I(κ.m)(sh†)[out↦res]
            Sh shDDagger = Sh.empty();
            for (String kappa : receiverClasses) {
                String key = kappa + "." + methodKey;
                AbstractDenotation<Sh> den = I.of(key);
                if (den == null) continue;
                Sh calleeResult = den.apply(shDagger);
                shDDagger = shDDagger.union(calleeResult.renameVar("out", res));
            }

            // sh^♭ = sh‡ ∪ {(res,p) | (res,res)∈sh‡ ∧ p∈pars ∧ (p,p)∈sh}
            Sh shFlat = shDDagger;
            if (shDDagger.contains(res, res)) {
                for (String p : pars) {
                    if (sh.contains(p, p)) {
                        shFlat = shFlat.union(Sh.pair(res, p));
                    }
                }
            }

            // SE result = (sh ∪ sh^♭)^*_{pars}
            return sh.union(shFlat).starClosure(pars, sv);
        };
    }

    // =========================================================================
    // Private helpers — setVar and setField
    // =========================================================================

    /**
     * setVar^v(shExpr) = shExpr|_{-v}[res↦v].
     *
     * <p>Used by {@link #scAssign}: removes old binding of v, then renames
     * res to v. Fig 4 of Secci &amp; Spoto SAS 2005.
     */
    private static Sh setVar(Sh shExpr, String v, String res) {
        return shExpr.restrictMinus(v).renameVar(res, v);
    }

    /**
     * setField^{v,f}(shExpr) = (((shExpr ∪ {(v,res)})^*_{res})|_{-res})^*_v
     * if (v,v) ∈ shExpr; ∅ otherwise.
     *
     * <p>Fig 4 of Secci &amp; Spoto SAS 2005. The star-closures propagate
     * sharing through the field write.
     *
     * @param shExpr    sh after SE[exp] (contains res)
     * @param v         field receiver variable
     * @param res       result variable name (from SE[exp])
     * @param svWithRes SV_τ for the intermediate scope containing res
     * @param svResult  SV_τ for the final scope (without res)
     */
    private static Sh setField(Sh shExpr, String v, String res,
                                SVtau svWithRes, SVtau svResult) {
        if (!shExpr.contains(v, v)) return Sh.empty();
        Set<String> resSet = Collections.singleton(res);
        Set<String> vSet   = Collections.singleton(v);
        Sh step1 = shExpr.union(Sh.pair(v, res));
        Sh step2 = step1.starClosure(resSet, svWithRes);
        Sh step3 = step2.restrictMinus(res);
        return step3.starClosure(vSet, svResult);
    }

    // =========================================================================
    // Command denotations — SC_τ^I[[com]] : Sh_τ → Sh_τ  (Fig 4)
    // =========================================================================

    /**
     * SC[v := exp](sh) = setVar^v(SE[exp](sh)).
     *
     * <p>Fig 4 of Secci &amp; Spoto SAS 2005.
     *
     * @param v          target variable (left-hand side)
     * @param exprDenot  SE[exp] — expression denotation introducing "res"
     */
    public static AbstractDenotation<Sh> scAssign(final String v,
                                                   final AbstractDenotation<Sh> exprDenot) {
        return sh -> setVar(exprDenot.apply(sh), v, "res");
    }

    /**
     * SC[v.f := exp](sh) = setField^{v,f}(SE[exp](sh)).
     *
     * <p>Fig 4 of Secci &amp; Spoto SAS 2005.
     *
     * @param v          field receiver variable
     * @param exprDenot  SE[exp] — introduces "res" for the value being stored
     * @param svWithRes  SV_τ for the intermediate scope (with res of exp's type)
     * @param svResult   SV_τ for the final scope (without res)
     */
    public static AbstractDenotation<Sh> scFieldAssign(
            final String v,
            final AbstractDenotation<Sh> exprDenot,
            final SVtau svWithRes,
            final SVtau svResult) {
        return sh -> setField(exprDenot.apply(sh), v, "res", svWithRes, svResult);
    }

    /**
     * SC[if v=w then com1 else com2](sh) = SC[com1](sh) ∪ SC[com2](sh).
     *
     * <p>Both branches are possible (non-deterministic). Fig 4.
     */
    public static AbstractDenotation<Sh> scIfVarEqVar(
            final AbstractDenotation<Sh> thenBranch,
            final AbstractDenotation<Sh> elseBranch,
            final SharingDomain dom) {
        return sh -> dom.lub(thenBranch.apply(sh), elseBranch.apply(sh));
    }

    /**
     * SC[if v=null then com1 else com2](sh).
     *
     * <p>Fig 4 of Secci &amp; Spoto SAS 2005:
     * <ul>
     *   <li>If (v,v) ∈ sh: both branches are reachable; in the then-branch v
     *       is null so we use sh|_{-v}.</li>
     *   <li>If (v,v) ∉ sh: v is definitely null, only the then-branch is
     *       reachable.</li>
     * </ul>
     */
    public static AbstractDenotation<Sh> scIfVarEqNull(
            final String v,
            final AbstractDenotation<Sh> thenBranch,
            final AbstractDenotation<Sh> elseBranch,
            final SharingDomain dom) {
        return sh -> {
            Sh thenResult = thenBranch.apply(sh.restrictMinus(v));
            if (!sh.contains(v, v)) return thenResult;
            return dom.lub(thenResult, elseBranch.apply(sh));
        };
    }

    /**
     * Sequential composition of a command sequence (left fold; empty = identity).
     *
     * <p>Corresponds to SC[{com1;...;comp}] = SC[comp] ∘ … ∘ SC[com1].
     * Fig 4 of Secci &amp; Spoto SAS 2005.
     */
    @SafeVarargs
    public static AbstractDenotation<Sh> seq(final AbstractDenotation<Sh>... steps) {
        return sh -> {
            Sh state = sh;
            for (AbstractDenotation<Sh> step : steps) {
                state = step.apply(state);
            }
            return state;
        };
    }
}
