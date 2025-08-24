package fr.univreunion.bcterm.analysis.aliasing.arcs;

import java.util.ArrayList;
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
 * Propagation arc for {@code load k t}.
 *
 * <p>Fig 4 rule #3 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = A_r ∪ {E[s_j / l_k] | E ∈ A_r}   for r ∉ {k, |τ|}
 *        = A_k ∪ {s_j}                         for r = k
 *        = A_k ∪ {l_k}                         for r = |τ|
 * </pre>
 * {@code s_j} is the new stack slot pushed by the load; it is a copy of {@code l_k}.
 */
public final class LoadArc extends ACGArc {

    private final int localIndex; // k
    private final int srcLocals;  // i
    private final int srcStack;   // j (before load, so s_j is new after)

    public LoadArc(ACGNode src, ACGNode dst, int localIndex, int srcLocals, int srcStack) {
        super(Arrays.asList(src), dst);
        this.localIndex = localIndex;
        this.srcLocals  = srcLocals;
        this.srcStack   = srcStack;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState A = sourceStates.get(0);
        int tau = srcLocals + srcStack; // |τ| before load

        String localName = "l" + localIndex;    // l_k
        String newStack  = "s" + srcStack;       // s_j (the new top)

        AliasExpression sj  = AliasExpression.var(newStack);
        AliasExpression lk  = AliasExpression.var(localName);

        Set<AliasExpression> lkAliases = A.getAliases(localIndex); // A_k

        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(tau + 1);
        for (int r = 0; r < tau; r++) {
            if (r == localIndex) {
                // A'_k = A_k ∪ {s_j}
                Set<AliasExpression> s = new LinkedHashSet<AliasExpression>(lkAliases);
                s.add(sj);
                components.add(s);
            } else {
                // A'_r = A_r ∪ {E[s_j/l_k] | E ∈ A_r}
                components.add(ArcUtils.addSubstituted(A.getAliases(r), localName, sj));
            }
        }
        // r = |τ|: new top-of-stack s_j → A_k ∪ {l_k}
        Set<AliasExpression> newTopAliases = new LinkedHashSet<AliasExpression>(lkAliases);
        newTopAliases.add(lk);
        components.add(newTopAliases);

        return AliasingState.of(components);
    }
}
