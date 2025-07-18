package fr.univreunion.bcterm.analysis.sharing;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.fixpoint.AnalysisContext;
import fr.univreunion.bcterm.analysis.fixpoint.StackCallSummaryDomain;
import fr.univreunion.bcterm.analysis.typing.TypeAnalysis;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.program.BasicBlock;

/**
 * Sharing domain adapter for the CFG worklist engine.
 */
public final class SharingDomain extends StackCallSummaryDomain<SharingState> {
    @Override
    public SharingState copy(SharingState state) {
        return state.copy();
    }

    @Override
    public SharingState join(SharingState left, SharingState right) {
        return left.union(right);
    }

    @Override
    public boolean same(SharingState left, SharingState right) {
        return left.equals(right);
    }

    @Override
    public SharingState transferEdge(BasicBlock from, BasicBlock to, SharingState input, AnalysisContext context) {
        List<BytecodeInstruction> toInstrs = to.getInstructions();
        if (toInstrs.isEmpty() || input.getStackSize() == 0) return copy(input);
        BytecodeInstruction first = toInstrs.get(0);
        boolean isNullBranch = first instanceof IfEqOfTypeInstruction;
        if (!isNullBranch && !(first instanceof IfNeOfTypeInstruction)) return copy(input);
        SharingState result = copy(input);
        if (isNullBranch) {
            result.removeSharingPairsFor(result.peekStack());
        }
        return result;
    }

    @Override
    protected SharingState transferInstruction(BytecodeInstruction instruction, SharingState input,
            AnalysisContext context) {
        return SharingAbstractInterpreter.execute(instruction, input.copy(), context.getCallContext());
    }

    @Override
    protected void actualPopped(SharingState output, String actual) {
        output.removeSharingPairsFor(actual);
    }

    @Override
    protected void importSummary(SharingState output, SharingState summaryExit, Map<String, String> mapping,
            CallSummaryContext call) {
        // SV_τ filter (Definition 16, Secci & Spoto SAS 2005): prune pairs where the declared
        // types of the two variables cannot share (e.g., either is a JVM primitive).
        for (SharingPair pair : summaryExit.getSharingPairs()) {
            String left = mapping.get(pair.getVar1());
            String right = mapping.get(pair.getVar2());
            if (left != null && right != null
                    && TypeAnalysis.canShare(output.getLocalType(left), output.getLocalType(right))) {
                output.addSharingPair(left, right);
            }
        }
        // Paper Section 5.3 Step 3: star-close w.r.t. surviving actuals (non-return formals)
        Set<String> survivingActuals = new HashSet<>(call.getActualsBottomToTop());
        output.starClosureWrtV(survivingActuals);
    }

    @Override
    protected String canonicalActual(SharingState state, String actual) {
        for (String sharingVar : state.getSharingVarsWith(actual)) {
            if (!sharingVar.startsWith("s")) {
                return sharingVar;
            }
        }
        return actual;
    }
}
