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
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * 2-1 propagation arc for side-effect aliasing at a call site.
 *
 * <p>Fig 5 rule #18 of Nikolić &amp; Spoto ICTAC 2012, p.83:
 * <pre>
 *   source 0: caller state before the call
 *   source 1: callee exit state (for field side-effects)
 * </pre>
 * For each component in the post-call state, retains caller-side expressions
 * that are not affected by the call instruction (i.e., whose field-access
 * subexpressions are not in the call's write-set).
 */
public final class SideEffectsArc extends ACGArc {

    private final TypeEnvironment tauCallerBefore;
    private final TypeEnvironment tauCallerAfter;
    private final CallInstruction callIns;
    private final Map<String, Set<String>> methodsMightWriteFields;

    /**
     * @param callerBefore     caller node before the call
     * @param calleeExit       callee exit node (side-effect context)
     * @param dst              caller node after the call
     * @param tauCallerBefore  caller τ before call
     * @param tauCallerAfter   caller τ after call
     * @param callIns          the call instruction
     * @param mmf              methods-might-write-fields map
     */
    public SideEffectsArc(ACGNode callerBefore, ACGNode calleeExit, ACGNode dst,
                          TypeEnvironment tauCallerBefore, TypeEnvironment tauCallerAfter,
                          CallInstruction callIns, Map<String, Set<String>> mmf) {
        super(Arrays.asList(callerBefore, calleeExit), dst);
        this.tauCallerBefore = tauCallerBefore;
        this.tauCallerAfter = tauCallerAfter;
        this.callIns = callIns;
        this.methodsMightWriteFields = mmf;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState callerBefore = sourceStates.get(0);
        // Source 1 (callee exit) is available for future refinements but not
        // needed for the conservative filterUnaffected approach used here.

        int postSize = tauCallerAfter.size();
        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(postSize);

        for (int r = 0; r < postSize && r < callerBefore.size(); r++) {
            components.add(ArcUtils.filterUnaffected(
                    callerBefore.getAliases(r), tauCallerBefore, tauCallerAfter,
                    callIns, methodsMightWriteFields));
        }

        return AliasingState.of(components);
    }
}
