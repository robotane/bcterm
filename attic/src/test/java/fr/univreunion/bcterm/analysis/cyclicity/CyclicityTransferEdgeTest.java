package fr.univreunion.bcterm.analysis.cyclicity;

import java.util.Collections;

import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.jvm.state.Value;
import fr.univreunion.bcterm.program.BasicBlock;
import junit.framework.TestCase;

public class CyclicityTransferEdgeTest extends TestCase {

    public void testNullBranchRemovesCyclicVar() {
        CyclicityState state = new CyclicityState();
        state.pushToStack("s0");
        state.addPossiblyCyclic("s0");

        BasicBlock nullBlock = new BasicBlock(1,
                Collections.singletonList(new IfEqOfTypeInstruction(Value.NULL)));
        CyclicityState result = new CyclicityDomain().transferEdge(null, nullBlock, state, null);

        assertFalse("s0 must not be cyclic on null branch (null => not cyclic)", result.isPossiblyCyclic("s0"));
    }

    public void testNonNullBranchPreservesCyclicVar() {
        CyclicityState state = new CyclicityState();
        state.pushToStack("s0");
        state.addPossiblyCyclic("s0");

        BasicBlock nonNullBlock = new BasicBlock(2,
                Collections.singletonList(new IfNeOfTypeInstruction(Value.NULL)));
        CyclicityState result = new CyclicityDomain().transferEdge(null, nonNullBlock, state, null);

        assertTrue("s0 must remain cyclic on non-null branch", result.isPossiblyCyclic("s0"));
    }
}
