package fr.univreunion.bcterm.analysis.aliasing.arcs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.ACGArc;
import fr.univreunion.bcterm.analysis.aliasing.ACGNode;
import fr.univreunion.bcterm.analysis.aliasing.AliasExpression;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;

/**
 * Propagation arc for {@code inc k x}.
 *
 * <p>Fig 4 rule #9 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_k = ∅
 *   A'_r = {E[l_k ⊕ x / l_k] | E ∈ A_r}   if r ≠ k
 * </pre>
 * {@code l_k} is overwritten; every expression containing {@code l_k} is
 * substituted with {@code BinOp(l_k, x)} since after the instruction
 * old {@code l_k} = new {@code l_k} − x.  Expressions where the substitution
 * would exceed {@link AliasExpression#MAX_HEIGHT} are dropped.
 */
public final class IncArc extends ACGArc {

    private final int localIndex; // k
    private final int increment;  // x
    private final int tauSize;    // |τ|

    public IncArc(ACGNode src, ACGNode dst, int localIndex, int increment, int tauSize) {
        super(Arrays.asList(src), dst);
        this.localIndex = localIndex;
        this.increment = increment;
        this.tauSize = tauSize;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState A = sourceStates.get(0);
        String lk = "l" + localIndex;
        AliasExpression replacement = AliasExpression.binOp(
                AliasExpression.var(lk), AliasExpression.intLit(increment));

        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(tauSize);
        for (int r = 0; r < tauSize; r++) {
            if (r == localIndex) {
                components.add(Collections.<AliasExpression>emptySet());
            } else {
                Set<AliasExpression> Ar = A.getAliases(r);
                Set<AliasExpression> result = new LinkedHashSet<AliasExpression>();
                for (AliasExpression e : Ar) {
                    if (e.vars().contains(lk) && replacement != null) {
                        AliasExpression sub = e.substitute(lk, replacement);
                        if (sub != null && sub.height() <= AliasExpression.MAX_HEIGHT) {
                            result.add(sub);
                        }
                        // drop if substitution height exceeds MAX_HEIGHT
                    } else {
                        result.add(e);
                    }
                }
                components.add(result);
            }
        }
        return AliasingState.of(components);
    }
}
