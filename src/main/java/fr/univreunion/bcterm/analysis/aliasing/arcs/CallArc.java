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
 * Propagation arc for the exceptional exit of a {@code call} instruction.
 *
 * <p>Fig 4 rule #14 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = {E ∈ A_r | noStackElements(E)}   for 0 ≤ r &lt; i
 *   A'_i = ∅                                 (thrown exception: no known aliases)
 * </pre>
 * When a call throws, all stack arguments are consumed; the exception at the
 * catch-handler entry has no definite aliases.
 */
public final class CallArc extends ACGArc {

    private final int localsCount; // i

    public CallArc(ACGNode src, ACGNode dst, int localsCount) {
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
