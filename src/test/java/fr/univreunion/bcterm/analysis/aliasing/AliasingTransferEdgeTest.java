package fr.univreunion.bcterm.analysis.aliasing;

import java.util.Collections;

import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.jvm.state.Value;
import fr.univreunion.bcterm.program.BasicBlock;
import junit.framework.TestCase;

public class AliasingTransferEdgeTest extends TestCase {

    public void testNullBranchRemovesAliasPairs() {
        AliasingState state = new AliasingState();
        state.pushToStack("s0");
        state.addAliasPair("s0", "l0");

        BasicBlock nullBlock = new BasicBlock(1,
                Collections.singletonList(new IfEqOfTypeInstruction(Value.NULL)));
        AliasingState result = new AliasingDomain().transferEdge(null, nullBlock, state, null);

        assertFalse("s0 must have no aliases on null branch (null => no aliases)", result.areAliases("s0", "l0"));
    }

    public void testNonNullBranchPreservesAliasPairs() {
        AliasingState state = new AliasingState();
        state.pushToStack("s0");
        state.addAliasPair("s0", "l0");

        BasicBlock nonNullBlock = new BasicBlock(2,
                Collections.singletonList(new IfNeOfTypeInstruction(Value.NULL)));
        AliasingState result = new AliasingDomain().transferEdge(null, nonNullBlock, state, null);

        assertTrue("s0 must remain aliased to l0 on non-null branch", result.areAliases("s0", "l0"));
    }
}
