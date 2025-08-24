package fr.univreunion.bcterm.analysis.aliasing.arcs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.ACGArc;
import fr.univreunion.bcterm.analysis.aliasing.ACGNode;
import fr.univreunion.bcterm.analysis.aliasing.AliasExpression;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.aliasing.ArcUtils;
import fr.univreunion.bcterm.bytecode.ConditionalOperand;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Propagation arc for {@code ifeq t}.
 *
 * <p>Fig 4 rule #7 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = {E ∈ A_r | ¬canBeAffected(E, ins)}
 * </pre>
 * The top-of-stack comparison value is consumed; |τ'| = |τ| − 1.
 */
public final class IfeqArc extends ACGArc {

    private final TypeEnvironment tau;
    private final TypeEnvironment tauPrime;
    private final Map<String, Set<String>> methodsMightWriteFields;

    public IfeqArc(ACGNode src, ACGNode dst, TypeEnvironment tau, TypeEnvironment tauPrime,
                   Map<String, Set<String>> methodsMightWriteFields) {
        super(Arrays.asList(src), dst);
        this.tau = tau;
        this.tauPrime = tauPrime;
        this.methodsMightWriteFields = methodsMightWriteFields;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState A = sourceStates.get(0);
        IfEqOfTypeInstruction ins = new IfEqOfTypeInstruction(ConditionalOperand.NULL_REFERENCE);
        int newSize = tauPrime.size();
        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(newSize);
        for (int r = 0; r < newSize; r++) {
            components.add(ArcUtils.filterUnaffected(
                    A.getAliases(r), tau, tauPrime, ins, methodsMightWriteFields));
        }
        return AliasingState.of(components);
    }
}
