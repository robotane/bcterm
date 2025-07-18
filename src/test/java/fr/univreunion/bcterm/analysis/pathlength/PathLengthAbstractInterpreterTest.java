package fr.univreunion.bcterm.analysis.pathlength;

import fr.univreunion.bcterm.jvm.instruction.GetFieldInstruction;
import junit.framework.TestCase;

public class PathLengthAbstractInterpreterTest extends TestCase {

    /**
     * NC_τ: getfield of a String-typed field must assign PL=0 (same as a primitive field),
     * since String cannot appear in cyclic list structures.
     */
    public void testStringFieldGetFieldAssignsZero() {
        PathLengthState state = new PathLengthState();
        state.pushToStack("s0");
        state.put("s0", PathLengthState.ZERO, 5);  // PL(s0) <= 5

        GetFieldInstruction getField = new GetFieldInstruction("label", "String");
        PathLengthAbstractInterpreter.execute(getField, state, "test");

        assertEquals(1, state.getStackSize());
        String result = state.getStackVariables().get(0);
        // PL(result) = 0 (String field, NC_τ)
        assertEquals(0, state.get(result, PathLengthState.ZERO));
        assertEquals(0, state.get(PathLengthState.ZERO, result));
    }

    /**
     * GAP 2: non-cyclic getfield must add only the upper bound PL(result) ≤ PL(obj) - 1.
     * The old assign() call set a symmetric equality, which propagated a spurious lower
     * bound PL(result) ≥ PL(obj) - 1 when PL(obj) had a concrete lower bound.
     */
    public void testNonCyclicGetFieldAddsOnlyUpperBound() {
        PathLengthState state = new PathLengthState();
        state.pushToStack("s0");
        // PL(s0) ≤ 5 and PL(s0) ≥ 2
        state.put("s0", PathLengthState.ZERO, 5);
        state.put(PathLengthState.ZERO, "s0", -2);

        GetFieldInstruction getField = new GetFieldInstruction("next");
        // No ANALYSIS_RESULT_CYCLIC_VARS attached → non-cyclic path
        PathLengthAbstractInterpreter.execute(getField, state, "test");

        assertEquals(1, state.getStackSize());
        String result = state.getStackVariables().get(0);

        // Upper bound must be derived: PL(result) ≤ 5 - 1 = 4
        assertEquals(4, state.get(result, PathLengthState.ZERO));

        // No spurious lower bound: old assign() would give D[ZERO][result] = -2 + 1 = -1
        // (i.e., PL(result) ≥ 1), which is unsound for multi-field objects.
        int lowerBoundEntry = state.get(PathLengthState.ZERO, result);
        assertTrue("Spurious lower bound PL(result) >= 1 derived from obj lower bound",
                lowerBoundEntry >= 0);
    }
}
