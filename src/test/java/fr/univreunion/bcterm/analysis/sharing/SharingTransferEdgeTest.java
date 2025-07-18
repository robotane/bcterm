package fr.univreunion.bcterm.analysis.sharing;

import java.util.Collections;

import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.jvm.state.Value;
import fr.univreunion.bcterm.program.BasicBlock;
import junit.framework.TestCase;

public class SharingTransferEdgeTest extends TestCase {

    public void testNullBranchRemovesSharingPairs() {
        SharingState state = new SharingState();
        state.pushToStack("s0");
        state.addSharingPair("s0", "l0");

        BasicBlock nullBlock = new BasicBlock(1,
                Collections.singletonList(new IfEqOfTypeInstruction(Value.NULL)));
        SharingState result = new SharingDomain().transferEdge(null, nullBlock, state, null);

        assertFalse("s0 must not share with l0 on null branch (null => no sharing)", result.mayShare("s0", "l0"));
    }

    public void testNonNullBranchPreservesSharingPairs() {
        SharingState state = new SharingState();
        state.pushToStack("s0");
        state.addSharingPair("s0", "l0");

        BasicBlock nonNullBlock = new BasicBlock(2,
                Collections.singletonList(new IfNeOfTypeInstruction(Value.NULL)));
        SharingState result = new SharingDomain().transferEdge(null, nonNullBlock, state, null);

        assertTrue("s0 must remain sharing with l0 on non-null branch", result.mayShare("s0", "l0"));
    }
}
