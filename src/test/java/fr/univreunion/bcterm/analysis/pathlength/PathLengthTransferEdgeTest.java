package fr.univreunion.bcterm.analysis.pathlength;

import java.util.Collections;

import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.jvm.state.Value;
import fr.univreunion.bcterm.program.BasicBlock;
import junit.framework.TestCase;

public class PathLengthTransferEdgeTest extends TestCase {

    public void testNullBranchAssignsZero() {
        PathLengthState state = new PathLengthState();
        state.pushToStack("s0");
        state.assignConst("s0", 5);

        BasicBlock nullBlock = new BasicBlock(1,
                Collections.singletonList(new IfEqOfTypeInstruction(Value.NULL)));
        PathLengthState result = new PathLengthDomain().transferEdge(null, nullBlock, state, null);

        assertEquals("s0 must be 0 on null branch", new PathLengthValue(0), result.getPathLength("s0"));
    }

    public void testNonNullBranchAddsLowerBound() {
        PathLengthState state = new PathLengthState();
        state.pushToStack("s0");
        state.assignConst("s0", 5);

        BasicBlock nonNullBlock = new BasicBlock(2,
                Collections.singletonList(new IfNeOfTypeInstruction(Value.NULL)));
        PathLengthState result = new PathLengthDomain().transferEdge(null, nonNullBlock, state, null);

        // addUpperBoundRelative(ZERO, s0, -1) means PL(ZERO) - PL(s0) <= -1, i.e. s0 >= 1
        // The upper bound of s0 should still be finite
        assertFalse("s0 path length must be finite on non-null branch", result.getPathLength("s0").isOmega());
        // ZERO - s0 <= -1 should be in the DBM: get(ZERO, s0) <= -1, i.e. 0 - s0 <= -1
        int bound = result.get(PathLengthState.ZERO, "s0");
        assertTrue("Lower bound: ZERO - s0 <= -1 must hold", bound <= -1);
    }

    public void testNonBranchEdgeCopiesState() {
        PathLengthState state = new PathLengthState();
        state.pushToStack("s0");
        state.assignConst("s0", 3);

        BasicBlock normalBlock = new BasicBlock(3,
                Collections.singletonList(new fr.univreunion.bcterm.jvm.instruction.LoadInstruction(0)));
        PathLengthState result = new PathLengthDomain().transferEdge(null, normalBlock, state, null);

        assertEquals("Non-branch edge must copy state unchanged", new PathLengthValue(3), result.getPathLength("s0"));
    }
}
