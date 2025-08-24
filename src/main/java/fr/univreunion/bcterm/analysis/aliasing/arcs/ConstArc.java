package fr.univreunion.bcterm.analysis.aliasing.arcs;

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
 * Propagation arc for {@code const x}.
 *
 * <p>Fig 4 rule #8 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = A_r    if r ≠ |τ|
 *        = {x}    if r = |τ|
 * </pre>
 */
public final class ConstArc extends ACGArc {

    private final AliasExpression pushedExpression;

    /**
     * @param pushedExpression {@code IntLiteral(x)} for integer constants,
     *                         {@code null} for {@code const null} (null → ∅)
     */
    public ConstArc(ACGNode src, ACGNode dst, AliasExpression pushedExpression) {
        super(Arrays.asList(src), dst);
        this.pushedExpression = pushedExpression;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState A = sourceStates.get(0);
        Set<AliasExpression> topAliases;
        if (pushedExpression != null) {
            topAliases = new LinkedHashSet<AliasExpression>();
            topAliases.add(pushedExpression);
        } else {
            topAliases = Collections.emptySet();
        }
        return A.extend(topAliases);
    }
}
