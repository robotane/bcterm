package fr.univreunion.bcterm.analysis.cyclicity;

import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.fixpoint.AnalysisContext;
import fr.univreunion.bcterm.analysis.fixpoint.StackCallSummaryDomain;
import fr.univreunion.bcterm.analysis.sharing.SharingPair;
import fr.univreunion.bcterm.analysis.sharing.SharingState;
import fr.univreunion.bcterm.analysis.typing.TypeAnalysis;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.CallInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.util.Constants;

/**
 * Cyclicity domain adapter for the CFG worklist engine.
 */
public final class CyclicityDomain extends StackCallSummaryDomain<CyclicityState> {
    @Override
    public CyclicityState copy(CyclicityState state) {
        return state.deepCopy();
    }

    @Override
    public CyclicityState join(CyclicityState left, CyclicityState right) {
        return left.union(right);
    }

    @Override
    public boolean same(CyclicityState left, CyclicityState right) {
        return left.equals(right);
    }

    @Override
    public CyclicityState transferEdge(BasicBlock from, BasicBlock to, CyclicityState input, AnalysisContext context) {
        List<BytecodeInstruction> toInstrs = to.getInstructions();
        if (toInstrs.isEmpty() || input.getStackSize() == 0) return copy(input);
        BytecodeInstruction first = toInstrs.get(0);
        boolean isNullBranch = first instanceof IfEqOfTypeInstruction;
        if (!isNullBranch && !(first instanceof IfNeOfTypeInstruction)) return copy(input);
        CyclicityState result = copy(input);
        if (isNullBranch) {
            result.removePossiblyCyclic(result.peekStack());
        }
        return result;
    }

    @Override
    protected CyclicityState transferInstruction(BytecodeInstruction instruction, CyclicityState input,
            AnalysisContext context) {
        return CyclicityAbstractInterpreter.execute(instruction, input.deepCopy(), context.getCallContext());
    }

    @Override
    protected void actualPopped(CyclicityState output, String actual) {
        output.removePossiblyCyclic(actual);
    }

    @Override
    protected void importSummary(CyclicityState output, CyclicityState summaryExit, Map<String, String> mapping,
            CallSummaryContext call) {
        for (CyclicVariable variable : summaryExit.getCyclicVariables()) {
            String mapped = mapping.get(variable.getVariableName());
            if (mapped != null) {
                output.addPossiblyCyclic(mapped);
            }
        }
    }

    @Override
    protected void afterSummaryImport(CyclicityState output, CallSummaryContext call) {
        // Paper Figure 4 GAP 4: SE step must also run on the interprocedural path (after summary
        // import). Variables sharing with any actual that are not in NC_τ become possibly cyclic.
        SharingState sharingState = sharingStateFromInstruction(call.getInstruction());
        if (sharingState != null) {
            for (String actual : call.getActualsBottomToTop()) {
                for (String sharingVar : sharingState.getSharingVarsWith(actual)) {
                    if (!TypeAnalysis.isNonCyclic(output.getLocalType(sharingVar))) {
                        output.addPossiblyCyclic(sharingVar);
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static SharingState sharingStateFromInstruction(CallInstruction instruction) {
        Object attached = instruction.getAnalysisResult(Constants.ANALYSIS_RESULT_SHARING_PAIRS);
        if (!(attached instanceof Set<?>)) return null;
        SharingState state = new SharingState();
        for (Object item : (Set<Object>) attached) {
            if (item instanceof SharingPair) {
                SharingPair pair = (SharingPair) item;
                state.addSharingPair(pair.getVar1(), pair.getVar2());
            }
        }
        state.computeTransitiveClosure();
        return state;
    }

    @Override
    protected String canonicalActual(CyclicityState state, String actual) {
        if (actual.startsWith("s")) {
            String localCandidate = "l" + actual.substring(1);
            if (state.isPossiblyCyclic(actual) == state.isPossiblyCyclic(localCandidate)) {
                return localCandidate;
            }
        }
        return actual;
    }
}
