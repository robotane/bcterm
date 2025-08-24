package fr.univreunion.bcterm.analysis.aliasing;

import java.util.Set;

/**
 * Predicate {@code mightMdf(E, F)} — whether a field in {@code F ⊆ ℱ_τ}
 * might be modified during the evaluation of expression {@code E}.
 *
 * <p>Def 9 of Nikolić &amp; Spoto ICTAC 2012, p.79:
 * <ul>
 *   <li>{@code mightMdf(n, F) = false} for every {@code n ∈ ℤ}.</li>
 *   <li>{@code mightMdf(v, F) = false} for every {@code v ∈ dom(τ)}.</li>
 *   <li>{@code mightMdf(E₁ ⊕ E₂, F) = mightMdf(E₁, F) ∨ mightMdf(E₂, F)}.</li>
 *   <li>{@code mightMdf(E.g, F) = mightMdf(E, F)}.</li>
 *   <li>{@code mightMdf(E₀.m(E₁,…,Eₙ), F) = true} if ∃ 0 ≤ i ≤ π s.t.
 *       {@code mightMdf(Eᵢ, F)} or if the execution of p might write a field
 *       from {@code F}.</li>
 * </ul>
 *
 * <p>"Execution of p might write a field from F" is decided by the caller via
 * the {@code methodsMightWriteFields} map, which maps each method signature to
 * the set of fields it might write (conservatively).  In the absence of that
 * information the sound default is {@code true} (assume every method might
 * modify any field).
 */
public final class MightMdf {

    private MightMdf() {}

    /**
     * Returns {@code true} if evaluating {@code e} might modify a field in {@code F}.
     *
     * @param e                        the expression to test
     * @param F                        the set of field names of interest
     * @param methodsMightWriteFields  map from method-name to the set of fields
     *                                 that method might write; {@code null} means
     *                                 "assume every method writes every field"
     */
    public static boolean mightMdf(AliasExpression e,
                                    Set<String> F,
                                    java.util.Map<String, Set<String>> methodsMightWriteFields) {
        if (e instanceof AliasExpression.IntLiteral) return false;
        if (e instanceof AliasExpression.Var)        return false;

        if (e instanceof AliasExpression.BinOp) {
            AliasExpression.BinOp b = (AliasExpression.BinOp) e;
            return mightMdf(b.getLeft(), F, methodsMightWriteFields)
                || mightMdf(b.getRight(), F, methodsMightWriteFields);
        }

        if (e instanceof AliasExpression.FieldAccess) {
            return mightMdf(((AliasExpression.FieldAccess) e).getReceiver(), F, methodsMightWriteFields);
        }

        if (e instanceof AliasExpression.MethodCall) {
            AliasExpression.MethodCall mc = (AliasExpression.MethodCall) e;
            // Check sub-expressions
            if (mightMdf(mc.getReceiver(), F, methodsMightWriteFields)) return true;
            for (AliasExpression arg : mc.getArgs()) {
                if (mightMdf(arg, F, methodsMightWriteFields)) return true;
            }
            // Check whether the method itself might write a field in F
            if (methodsMightWriteFields == null) return true; // conservative
            Set<String> written = methodsMightWriteFields.get(mc.getMethod());
            if (written == null) return true; // unknown method: conservative
            for (String f : F) {
                if (written.contains(f)) return true;
            }
            return false;
        }

        return true; // unknown expression type: conservative
    }

    /**
     * Overload for a single field name (common case).
     */
    public static boolean mightMdf(AliasExpression e,
                                    String fieldName,
                                    java.util.Map<String, Set<String>> methodsMightWriteFields) {
        java.util.Set<String> singleton = java.util.Collections.singleton(fieldName);
        return mightMdf(e, singleton, methodsMightWriteFields);
    }
}
