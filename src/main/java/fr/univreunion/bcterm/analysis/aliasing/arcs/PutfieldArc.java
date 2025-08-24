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
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Propagation arc for {@code putfield f}.
 *
 * <p>Fig 4 rule #6 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = {E ∈ A_r | ¬canBeAffected(E, ins)}
 * </pre>
 * Pops the value {@code s_{j-1}} and receiver {@code s_{j-2}}; |τ'| = |τ| − 2.
 * Any expression referencing field {@code f} or the two consumed stack slots
 * is removed by the {@code canBeAffected} filter.
 */
public final class PutfieldArc extends ACGArc {

    private final String fieldName;
    private final TypeEnvironment tau;
    private final TypeEnvironment tauPrime;
    private final Map<String, Set<String>> methodsMightWriteFields;

    public PutfieldArc(ACGNode src, ACGNode dst, String fieldName,
                       TypeEnvironment tau, TypeEnvironment tauPrime,
                       Map<String, Set<String>> methodsMightWriteFields) {
        super(Arrays.asList(src), dst);
        this.fieldName = fieldName;
        this.tau = tau;
        this.tauPrime = tauPrime;
        this.methodsMightWriteFields = methodsMightWriteFields;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState A = sourceStates.get(0);
        PutFieldInstruction ins = new PutFieldInstruction(fieldName);
        // τ' has |τ| - 2 components (pops 2 stack slots)
        int tauPrimeSize = tauPrime.size();

        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(tauPrimeSize);
        for (int r = 0; r < tauPrimeSize; r++) {
            components.add(ArcUtils.filterUnaffected(
                    A.getAliases(r), tau, tauPrime, ins, methodsMightWriteFields));
        }
        return AliasingState.of(components);
    }
}
