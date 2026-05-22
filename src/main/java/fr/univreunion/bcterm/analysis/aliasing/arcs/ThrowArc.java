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
 * Propagation arc for {@code throw}.
 *
 * <p>Fig 4 rule #13 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = {E ∈ A_r | noStackElements(E)}   for 0 ≤ r &lt; i
 *   A'_i = ∅                                 (thrown exception: no known aliases)
 * </pre>
 * The exception node τ' has i locals and 1 exception slot; the thrown object
 * is a freshly-observed value with no definite alias information.
 */
public final class ThrowArc extends ACGArc {

    private final int localsCount; // i

    public ThrowArc(ACGNode src, ACGNode dst, int localsCount) {
        super(Arrays.asList(src), dst);
        this.localsCount = localsCount;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState A = sourceStates.get(0);
        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(localsCount + 1);
        for (int r = 0; r < localsCount; r++) {
            components.add(ArcUtils.filterNoStack(A.getAliases(r)));
        }
        components.add(Collections.<AliasExpression>emptySet());
        return AliasingState.of(components);
    }
}
