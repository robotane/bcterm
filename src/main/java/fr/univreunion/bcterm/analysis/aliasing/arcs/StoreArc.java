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
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Propagation arc for {@code store k t}.
 *
 * <p>Fig 4 rule #4 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = {E ∈ A_r       | ¬canBeAffected(E, ins)}   if r ≠ k
 *        = {E ∈ A_{|τ|-1} | ¬canBeAffected(E, ins)}   if r = k
 * </pre>
 * Pops the top of stack into local {@code l_k}; τ' has one fewer stack slot.
 */
public final class StoreArc extends ACGArc {

    private final int localIndex; // k
    private final TypeEnvironment tau;
    private final TypeEnvironment tauPrime;
    private final Map<String, Set<String>> methodsMightWriteFields;

    public StoreArc(ACGNode src, ACGNode dst, int localIndex,
                    TypeEnvironment tau, TypeEnvironment tauPrime,
                    Map<String, Set<String>> methodsMightWriteFields) {
        super(Arrays.asList(src), dst);
        this.localIndex = localIndex;
        this.tau = tau;
        this.tauPrime = tauPrime;
        this.methodsMightWriteFields = methodsMightWriteFields;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState A = sourceStates.get(0);
        int tauSize = tau.size();       // |τ|
        StoreInstruction ins = new StoreInstruction(localIndex);

        // τ' has tauSize - 1 components (the stack top is popped)
        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(tauSize - 1);
        for (int r = 0; r < tauSize - 1; r++) {
            if (r == localIndex) {
                // A'_k = {E ∈ A_{|τ|-1} | ¬canBeAffected(E, ins)}
                components.add(ArcUtils.filterUnaffected(
                        A.getAliases(tauSize - 1), tau, tauPrime, ins, methodsMightWriteFields));
            } else {
                // A'_r = {E ∈ A_r | ¬canBeAffected(E, ins)}
                components.add(ArcUtils.filterUnaffected(
                        A.getAliases(r), tau, tauPrime, ins, methodsMightWriteFields));
            }
        }
        return AliasingState.of(components);
    }
}
