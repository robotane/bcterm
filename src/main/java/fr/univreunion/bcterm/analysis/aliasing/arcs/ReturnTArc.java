package fr.univreunion.bcterm.analysis.aliasing.arcs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.ACGArc;
import fr.univreunion.bcterm.analysis.aliasing.ACGNode;
import fr.univreunion.bcterm.analysis.aliasing.AliasExpression;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.aliasing.ArcUtils;

/**
 * Propagation arc for {@code return t} (with return value).
 *
 * <p>Fig 4 rule #12 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = {E ∈ A_r       | noStackElements(E)}   for 0 ≤ r &lt; i
 *   A'_i = {E ∈ A_{|τ|-1} | noStackElements(E)}   (return-value slot)
 * </pre>
 * The exit node τ' has i locals and 1 return slot; the return value's aliases
 * come from the top-of-stack filtered by noStackElements.
 */
public final class ReturnTArc extends ACGArc {

    private final int localsCount; // i

    public ReturnTArc(ACGNode src, ACGNode dst, int localsCount) {
        super(Arrays.asList(src), dst);
        this.localsCount = localsCount;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState A = sourceStates.get(0);
        int tauSize = A.size();
        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(localsCount + 1);
        for (int r = 0; r < localsCount; r++) {
            components.add(ArcUtils.filterNoStack(A.getAliases(r)));
        }
        // return-value slot: aliases from top-of-stack, filtered
        Set<AliasExpression> retAliases = tauSize > 0
                ? ArcUtils.filterNoStack(A.getAliases(tauSize - 1))
                : Collections.<AliasExpression>emptySet();
        components.add(retAliases);
        return AliasingState.of(components);
    }
}
