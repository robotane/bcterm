package fr.univreunion.bcterm.analysis.aliasing.arcs;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.ACGArc;
import fr.univreunion.bcterm.analysis.aliasing.ACGNode;
import fr.univreunion.bcterm.analysis.aliasing.AliasExpression;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.aliasing.ArcUtils;

/**
 * Propagation arc for {@code dup t}.
 *
 * <p>Fig 4 rule #1 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = A_r ∪ {E[s_j / s_{j-1}] | E ∈ A_r}   for r &lt; |τ| − 1
 *        = A_{|τ|-1} ∪ {s_j}                       for r = |τ| − 1
 *        = A_{|τ|-1} ∪ {s_{j-1}}                   for r = |τ|
 * </pre>
 * {@code s_j} is the new top of stack (a copy of {@code s_{j-1}}).
 */
public final class DupArc extends ACGArc {

    private final int srcLocals;  // i in τ (number of locals)
    private final int srcStack;   // j in τ (number of stack slots before dup)

    public DupArc(ACGNode src, ACGNode dst, int srcLocals, int srcStack) {
        super(Arrays.asList(src), dst);
        this.srcLocals = srcLocals;
        this.srcStack  = srcStack;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState A = sourceStates.get(0);
        int tau = srcLocals + srcStack; // |τ|
        String oldTop = "s" + (srcStack - 1); // s_{j-1}
        String newTop = "s" + srcStack;        // s_j

        AliasExpression newTopVar = AliasExpression.var(newTop);
        AliasExpression oldTopVar = AliasExpression.var(oldTop);

        // Rebuild |τ| existing components with s_{j-1} → s_j substitution
        List<Set<AliasExpression>> components = new java.util.ArrayList<Set<AliasExpression>>(tau + 1);
        for (int r = 0; r < tau - 1; r++) {
            // A'_r = A_r ∪ {E[s_j/s_{j-1}] | E ∈ A_r}
            components.add(ArcUtils.addSubstituted(A.getAliases(r), oldTop, newTopVar));
        }
        // r = |τ| - 1: A_{|τ|-1} ∪ {s_j}
        Set<AliasExpression> oldTopAliases = new LinkedHashSet<AliasExpression>(A.getAliases(tau - 1));
        oldTopAliases.add(newTopVar);
        components.add(oldTopAliases);

        // r = |τ|: A_{|τ|-1} ∪ {s_{j-1}}  (new component for s_j)
        Set<AliasExpression> newTopAliases = new LinkedHashSet<AliasExpression>(A.getAliases(tau - 1));
        newTopAliases.add(oldTopVar);
        components.add(newTopAliases);

        return AliasingState.of(components);
    }
}
