package fr.univreunion.bcterm.analysis.aliasing.arcs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import fr.univreunion.bcterm.analysis.aliasing.ACGArc;
import fr.univreunion.bcterm.analysis.aliasing.ACGNode;
import fr.univreunion.bcterm.analysis.aliasing.AliasExpression;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.aliasing.ArcUtils;

/**
 * Propagation arc for {@code catch} (exception handler entry).
 *
 * <p>Fig 4 rule #7 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = {E ∈ A_r | ¬canBeAffected(E, ins)}
 * </pre>
 *
 * <p>The {@code catch} arc transitions from the exceptional state (which has
 * the thrown exception at {@code s_0}) to the normal catch-handler state.
 * All expressions containing stack variables from the exceptional state are
 * filtered; the exception slot at the catch-handler entry gets ∅ (the
 * thrown exception is a freshly-captured value with no definite alias).
 *
 * <p>The destination τ has {@code i} locals and 1 stack slot (the exception).
 * The {@code localsCount} parameter specifies {@code i}.
 */
public final class CatchArc extends ACGArc {

    private final int localsCount;

    public CatchArc(ACGNode src, ACGNode dst, int localsCount) {
        super(Arrays.asList(src), dst);
        this.localsCount = localsCount;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState A = sourceStates.get(0);
        // Retain only locals with no stack elements; exception slot (r=i) gets ∅
        List<java.util.Set<AliasExpression>> components =
                new ArrayList<java.util.Set<AliasExpression>>(localsCount + 1);
        for (int r = 0; r < localsCount && r < A.size(); r++) {
            components.add(ArcUtils.filterNoStack(A.getAliases(r)));
        }
        // Exception slot: no alias expressions (Def 12, paper p.84)
        components.add(Collections.<AliasExpression>emptySet());
        return AliasingState.of(components);
    }
}
