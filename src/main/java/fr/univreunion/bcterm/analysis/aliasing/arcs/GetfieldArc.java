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
import fr.univreunion.bcterm.analysis.aliasing.MightMdf;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Propagation arc for {@code getfield f}.
 *
 * <p>Fig 4 rule #5 of Nikolić &amp; Spoto ICTAC 2012, p.82:
 * <pre>
 *   A'_r = {E ∈ A_r | ¬canBeAffected(E, ins)}                          if r ≠ |τ|−1
 *        = {E ∈ A_{|τ|-1} | ¬canBeAffected(E, ins)}
 *          ∪ {E.f | E ∈ A_{|τ|-1} ∧ ¬canBeAffected(E,ins) ∧ ¬mightMdf(E,{f})}
 *                                                                        if r = |τ|−1
 * </pre>
 * The receiver {@code s_{j-1}} is popped and the field value is pushed in its
 * place; |τ'| = |τ| (same size, but the top slot changes static type).
 */
public final class GetfieldArc extends ACGArc {

    private final String fieldName;
    private final TypeEnvironment tau;
    private final TypeEnvironment tauPrime;
    private final Map<String, Set<String>> methodsMightWriteFields;

    public GetfieldArc(ACGNode src, ACGNode dst, String fieldName,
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
        int tauSize = tau.size(); // |τ|
        GetFieldInstruction ins = new GetFieldInstruction(fieldName);

        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(tauSize);
        for (int r = 0; r < tauSize - 1; r++) {
            // A'_r = {E ∈ A_r | ¬canBeAffected(E, ins)}
            components.add(ArcUtils.filterUnaffected(
                    A.getAliases(r), tau, tauPrime, ins, methodsMightWriteFields));
        }

        // r = |τ| - 1 (top of stack — receiver replaced by field value)
        Set<AliasExpression> receiverAliases = A.getAliases(tauSize - 1);
        Set<AliasExpression> topFiltered = ArcUtils.filterUnaffected(
                receiverAliases, tau, tauPrime, ins, methodsMightWriteFields);

        Set<AliasExpression> newTop = new LinkedHashSet<AliasExpression>(topFiltered);
        // Add E.f for each E ∈ A_{|τ|-1} that is unaffected and cannot modify f
        for (AliasExpression e : topFiltered) {
            if (!MightMdf.mightMdf(e, fieldName, methodsMightWriteFields)) {
                AliasExpression fa = AliasExpression.fieldAccess(e, fieldName);
                if (fa != null) newTop.add(fa);
            }
        }
        components.add(newTop);

        return AliasingState.of(components);
    }
}
