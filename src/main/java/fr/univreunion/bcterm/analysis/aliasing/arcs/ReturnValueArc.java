package fr.univreunion.bcterm.analysis.aliasing.arcs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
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
 * 2-1 propagation arc for return-value propagation at a call site.
 *
 * <p>Fig 5 rule #17 of Nikolić &amp; Spoto ICTAC 2012, p.83:
 * <pre>
 *   source 0: caller state before the call
 *   source 1: callee exit (return) state
 * </pre>
 * Surviving caller-side expressions (those not affected by the call) are
 * carried forward; the return-value slot in the post-call state receives the
 * callee's return aliases filtered by {@code noStackElements}.
 */
public final class ReturnValueArc extends ACGArc {

    private final TypeEnvironment tauCallerBefore;
    private final TypeEnvironment tauCallerAfter;
    private final CallInstruction callIns;
    private final int calleeLocalsCount;
    private final boolean hasReturnValue;
    private final Map<String, Set<String>> methodsMightWriteFields;

    /**
     * @param callerBefore       caller node before the call
     * @param calleeReturn       callee exit/return node
     * @param dst                caller node after the call
     * @param tauCallerBefore    caller τ before call
     * @param tauCallerAfter     caller τ after call
     * @param callIns            the call instruction
     * @param calleeLocalsCount  number of locals in callee (index of callee's return slot)
     * @param hasReturnValue     true if the callee returns a non-void value
     * @param mmf                methods-might-write-fields map
     */
    public ReturnValueArc(ACGNode callerBefore, ACGNode calleeReturn, ACGNode dst,
                          TypeEnvironment tauCallerBefore, TypeEnvironment tauCallerAfter,
                          CallInstruction callIns, int calleeLocalsCount, boolean hasReturnValue,
                          Map<String, Set<String>> mmf) {
        super(Arrays.asList(callerBefore, calleeReturn), dst);
        this.tauCallerBefore = tauCallerBefore;
        this.tauCallerAfter = tauCallerAfter;
        this.callIns = callIns;
        this.calleeLocalsCount = calleeLocalsCount;
        this.hasReturnValue = hasReturnValue;
        this.methodsMightWriteFields = mmf;
    }

    @Override
    public AliasingState propagate(List<AliasingState> sourceStates) {
        AliasingState callerBefore = sourceStates.get(0);
        AliasingState calleeReturn = sourceStates.get(1);

        int postSize = tauCallerAfter.size();
        // If non-void: last slot in post-call = return value
        int survivorCount = hasReturnValue ? postSize - 1 : postSize;

        List<Set<AliasExpression>> components = new ArrayList<Set<AliasExpression>>(postSize);

        // Surviving caller slots: filter by canBeAffected(call)
        for (int r = 0; r < survivorCount && r < callerBefore.size(); r++) {
            components.add(ArcUtils.filterUnaffected(
                    callerBefore.getAliases(r), tauCallerBefore, tauCallerAfter,
                    callIns, methodsMightWriteFields));
        }

        if (hasReturnValue) {
            // Return-value slot: take callee's return aliases filtered by noStackElements
            int calleeReturnSlot = calleeLocalsCount;
            Set<AliasExpression> retAliases = calleeReturn.size() > calleeReturnSlot
                    ? ArcUtils.filterNoStack(calleeReturn.getAliases(calleeReturnSlot))
                    : Collections.<AliasExpression>emptySet();
            components.add(retAliases);
        }

        return AliasingState.of(components);
    }
}
