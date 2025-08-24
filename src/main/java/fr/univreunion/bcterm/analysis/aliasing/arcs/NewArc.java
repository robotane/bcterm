package fr.univreunion.bcterm.analysis.aliasing.arcs;

import java.util.Arrays;
import java.util.List;

import fr.univreunion.bcterm.analysis.aliasing.ACGArc;
import fr.univreunion.bcterm.analysis.aliasing.ACGNode;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;

/**
 * Propagation arc for {@code new κ}.
 *
 * <p>Fig 4 rule #2 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = A_r    if r ≠ |τ|
 *        = ∅       if r = |τ|
 * </pre>
 * A freshly-allocated object has no definite alias expressions.
 */
public final class NewArc extends ACGArc {

    public NewArc(ACGNode src, ACGNode dst) {
        super(Arrays.asList(src), dst);
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        // Push a new empty slot for the fresh object; existing sets are unchanged.
        return sourceStates.get(0).extend();
    }
}
