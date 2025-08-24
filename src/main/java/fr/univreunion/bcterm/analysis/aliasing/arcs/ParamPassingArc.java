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

/**
 * Propagation arc for parameter passing at a call site (call → callee entry).
 *
 * <p>Fig 5 rule #16 of Nikolić &amp; Spoto ICTAC 2012, p.83:
 * Conservative approximation: each callee parameter slot is initialised to ∅
 * (top of ⊑: no definite aliases known at callee entry).  This is sound for a
 * MUST aliasing analysis — the callee is analysed without assuming any aliasing
 * between its parameters.  Return-value and side-effect aliases are propagated
 * back to the caller by {@link ReturnValueArc} and {@link SideEffectsArc}.
 */
public final class ParamPassingArc extends ACGArc {

    private final int paramCount; // π = number of callee parameters including receiver

    public ParamPassingArc(ACGNode src, ACGNode dst, int paramCount) {
        super(Arrays.asList(src), dst);
        this.paramCount = paramCount;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(paramCount);
        for (int r = 0; r < paramCount; r++) {
            components.add(Collections.<AliasExpression>emptySet());
        }
        return AliasingState.of(components);
    }
}
