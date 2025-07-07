package fr.univreunion.bcterm.analysis.fixpoint;

import java.util.Arrays;
import java.util.Map;

import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityState;
import fr.univreunion.bcterm.analysis.pathlength.PathLengthState;
import fr.univreunion.bcterm.analysis.pathlength.PathLengthValue;
import fr.univreunion.bcterm.analysis.sharing.SharingState;
import junit.framework.TestCase;

public class StackFrameMergeTest extends TestCase {

    public void testComputesRightToLeftRenamingByStackPosition() {
        Map<String, String> renaming = StackFrameMerge.rightToLeftStackRenaming(
                Arrays.asList("left0", "left1"),
                Arrays.asList("right0", "right1"));

        assertEquals("left0", renaming.get("right0"));
        assertEquals("left1", renaming.get("right1"));
        assertEquals(2, renaming.size());
    }

    public void testRejectsJoinWithDifferentStackHeights() {
        try {
            StackFrameMerge.rightToLeftStackRenaming(
                    Arrays.asList("left0"),
                    Arrays.asList("right0", "right1"));
            fail("Expected stack-height mismatch to be rejected");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("different stack heights"));
        }
    }

    public void testRejectsInconsistentRightStackRenaming() {
        try {
            StackFrameMerge.rightToLeftStackRenaming(
                    Arrays.asList("left0", "left1"),
                    Arrays.asList("right0", "right0"));
            fail("Expected inconsistent stack renaming to be rejected");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("right stack variable right0"));
        }
    }

    public void testAliasingJoinRenamesRightStackFactsByPosition() {
        AliasingState left = new AliasingState();
        left.pushToStack("s0");
        left.addAliasPair("s0", "l0");

        AliasingState right = new AliasingState();
        right.pushToStack("tmp");
        right.addAliasPair("tmp", "l1");

        AliasingState joined = left.union(right);

        assertEquals(Arrays.asList("s0"), joined.getStackVariables());
        assertTrue(joined.areAliases("s0", "l0"));
        assertTrue(joined.areAliases("s0", "l1"));
        assertFalse(joined.areAliases("tmp", "l1"));
    }

    public void testSharingJoinRenamesRightStackFactsByPosition() {
        SharingState left = new SharingState();
        left.pushToStack("s0");
        left.addSharingPair("s0", "l0");

        SharingState right = new SharingState();
        right.pushToStack("tmp");
        right.addSharingPair("tmp", "l1");

        SharingState joined = left.union(right);

        assertEquals(Arrays.asList("s0"), joined.getStackVariables());
        assertTrue(joined.mayShare("s0", "l0"));
        assertTrue(joined.mayShare("s0", "l1"));
        assertFalse(joined.mayShare("tmp", "l1"));
    }

    public void testCyclicityJoinRenamesRightStackFactsByPosition() {
        CyclicityState left = new CyclicityState();
        left.pushToStack("s0");

        CyclicityState right = new CyclicityState();
        right.pushToStack("tmp");
        right.addPossiblyCyclic("tmp");

        CyclicityState joined = left.union(right);

        assertEquals(Arrays.asList("s0"), joined.getStackVariables());
        assertTrue(joined.isPossiblyCyclic("s0"));
        assertFalse(joined.isPossiblyCyclic("tmp"));
    }

    public void testPathLengthJoinRenamesRightStackBoundsByPosition() {
        PathLengthState left = new PathLengthState();
        left.pushToStack("s0");
        left.assignConst("s0", 1);

        PathLengthState right = new PathLengthState();
        right.pushToStack("tmp");
        right.assignConst("tmp", 2);

        PathLengthState joined = left.union(right);

        assertEquals(Arrays.asList("s0"), joined.getStackVariables());
        assertEquals(new PathLengthValue(2), joined.getPathLength("s0"));
        assertEquals(PathLengthValue.OMEGA, joined.getPathLength("tmp"));
    }
}
