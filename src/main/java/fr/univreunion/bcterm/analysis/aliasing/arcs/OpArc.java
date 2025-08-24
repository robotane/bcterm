package fr.univreunion.bcterm.analysis.aliasing.arcs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.aliasing.ACGArc;
import fr.univreunion.bcterm.analysis.aliasing.ACGNode;
import fr.univreunion.bcterm.analysis.aliasing.AliasExpression;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.aliasing.ArcUtils;
import fr.univreunion.bcterm.bytecode.AddInstruction;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Propagation arc for arithmetic operations ({@code add}, {@code sub}, etc.).
 *
 * <p>Fig 4 rule #10 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r         = {E ∈ A_r | ¬canBeAffected(E, ins)}         if r ≠ |τ'|−1
 *   A'_{|τ'|-1}  = {E₁ ⊕ E₂ | E₁ ∈ {E ∈ A_{|τ|-2} | ¬canBeAffected(E,ins)}
 *                            ∧ E₂ ∈ {E ∈ A_{|τ|-1} | ¬canBeAffected(E,ins)}}
 * </pre>
 * Pops {@code s_{j-1}} and {@code s_{j-2}}; pushes their BinOp; |τ'| = |τ| − 1.
 */
public final class OpArc extends ACGArc {

    private final TypeEnvironment tau;
    private final TypeEnvironment tauPrime;
    private final Map<String, Set<String>> methodsMightWriteFields;

    public OpArc(ACGNode src, ACGNode dst,
                 TypeEnvironment tau, TypeEnvironment tauPrime,
                 Map<String, Set<String>> methodsMightWriteFields) {
        super(Arrays.asList(src), dst);
        this.tau = tau;
        this.tauPrime = tauPrime;
        this.methodsMightWriteFields = methodsMightWriteFields;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState A = sourceStates.get(0);
        AddInstruction ins = new AddInstruction();
        int tauSize = tau.size();           // |τ|
        int tauPrimeSize = tauPrime.size(); // |τ'| = |τ| - 1

        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(tauPrimeSize);

        // r ∈ [0, |τ'| − 2]: standard canBeAffected filter
        for (int r = 0; r < tauPrimeSize - 1; r++) {
            components.add(ArcUtils.filterUnaffected(
                    A.getAliases(r), tau, tauPrime, ins, methodsMightWriteFields));
        }

        // r = |τ'| − 1 = |τ| − 2 (new top = BinOp of the two consumed operands)
        Set<AliasExpression> f1 = ArcUtils.filterUnaffected(
                A.getAliases(tauSize - 2), tau, tauPrime, ins, methodsMightWriteFields);
        Set<AliasExpression> f2 = ArcUtils.filterUnaffected(
                A.getAliases(tauSize - 1), tau, tauPrime, ins, methodsMightWriteFields);
        Set<AliasExpression> result = new LinkedHashSet<AliasExpression>();
        for (AliasExpression e1 : f1) {
            for (AliasExpression e2 : f2) {
                AliasExpression bo = AliasExpression.binOp(e1, e2);
                if (bo != null) result.add(bo);
            }
        }
        components.add(result);

        return AliasingState.of(components);
    }
}
