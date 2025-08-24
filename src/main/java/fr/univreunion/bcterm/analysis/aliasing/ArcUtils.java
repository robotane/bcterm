package fr.univreunion.bcterm.analysis.aliasing;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Shared helpers for ACG arc propagation rules (Fig 4 &amp; Fig 5 of
 * Nikolić &amp; Spoto ICTAC 2012).
 */
public final class ArcUtils {

    private ArcUtils() {}

    /**
     * {@code noStackElements(E)}: returns {@code true} if no stack variable
     * ({@code s_0, s_1, …}) appears in {@code vars(E)}.
     *
     * <p>Used by final arcs (rules #11–#13, Fig 4) to remove expressions that
     * reference stack slots when transferring to the exit/exception nodes.
     */
    public static boolean noStackElements(AliasExpression e) {
        for (String v : e.vars()) {
            if (v.startsWith("s")) return false;
        }
        return true;
    }

    /**
     * Filters a set of alias expressions by {@code ¬canBeAffected(E, ins)}.
     * Returns a new set containing only those expressions that are not affected
     * by {@code ins}.
     */
    public static Set<AliasExpression> filterUnaffected(Set<AliasExpression> A,
                                                   TypeEnvironment tau,
                                                   TypeEnvironment tauPrime,
                                                   BytecodeInstruction ins,
                                                   Map<String, Set<String>> mmf) {
        Set<AliasExpression> result = new LinkedHashSet<AliasExpression>();
        for (AliasExpression e : A) {
            if (!CanBeAffected.canBeAffected(e, tau, tauPrime, ins, mmf)) {
                result.add(e);
            }
        }
        return result;
    }

    /**
     * Filters a set of alias expressions keeping only those satisfying
     * {@code noStackElements}.
     */
    public static Set<AliasExpression> filterNoStack(Set<AliasExpression> A) {
        Set<AliasExpression> result = new LinkedHashSet<AliasExpression>();
        for (AliasExpression e : A) {
            if (noStackElements(e)) result.add(e);
        }
        return result;
    }

    /**
     * Returns {@code A ∪ {E[newVar / oldVar] | E ∈ A}}: for every expression in
     * {@code A}, if it contains {@code oldVar}, adds the substituted version
     * {@code E[replacement / oldVar]} to the result.  Height-bounded by
     * {@link AliasExpression#MAX_HEIGHT}.
     *
     * <p>Used by dup (rule #1) and load (rule #3).
     */
    public static Set<AliasExpression> addSubstituted(Set<AliasExpression> A,
                                                String oldVar,
                                                AliasExpression replacement) {
        Set<AliasExpression> result = new LinkedHashSet<AliasExpression>(A);
        for (AliasExpression e : A) {
            if (e.vars().contains(oldVar)) {
                AliasExpression sub = e.substitute(oldVar, replacement);
                if (sub != null && sub.height() <= AliasExpression.MAX_HEIGHT) {
                    result.add(sub);
                }
            }
        }
        return result;
    }
}
