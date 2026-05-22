package fr.univreunion.bcterm.analysis.aliasing.arcs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.ACGArc;
import fr.univreunion.bcterm.analysis.aliasing.ACGNode;
import fr.univreunion.bcterm.analysis.aliasing.AliasExpression;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.aliasing.ArcUtils;

/**
 * Propagation arc for {@code return} (void return).
 *
 * <p>Fig 4 rule #11 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = {E ∈ A_r | noStackElements(E)}   for 0 ≤ r &lt; i
 * </pre>
 * The exit node τ' has i locals and 0 stack slots; all expressions referencing
 * stack variables are removed since stack slots no longer exist at the exit.
 */
public final class ReturnVoidArc extends ACGArc {

    private final int localsCount; // i

    public ReturnVoidArc(ACGNode src, ACGNode dst, int localsCount) {
        super(Arrays.asList(src), dst);
        this.localsCount = localsCount;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState A = sourceStates.get(0);
        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(localsCount);
        for (int r = 0; r < localsCount; r++) {
            components.add(ArcUtils.filterNoStack(A.getAliases(r)));
        }
        return AliasingState.of(components);
    }
}
