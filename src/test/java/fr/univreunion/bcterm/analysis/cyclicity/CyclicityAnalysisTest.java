package fr.univreunion.bcterm.analysis.cyclicity;

import fr.univreunion.bcterm.analysis.sharing.SharingPair;
import fr.univreunion.bcterm.jvm.instruction.CallInstruction;
import fr.univreunion.bcterm.jvm.instruction.GetFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.NewInstruction;
import fr.univreunion.bcterm.util.Constants;
import junit.framework.TestCase;

import java.util.HashSet;
import java.util.Set;
import java.util.Arrays;
import java.util.List;

public class CyclicityAnalysisTest extends TestCase {

    /**
     * GAP 3: a call on non-cyclic locals must still apply the SE step and
     * remove sharing variables from nc, even when no param is currently cyclic.
     */
    public void testCallAlwaysAppliesSECleanup() {
        CyclicityState state = new CyclicityState();
        // l0 is non-cyclic (not in possiblyCyclic), l1 is non-cyclic too
        // Stack: push s0 as l0's representation for the call
        state.pushToStack("s0");

        // Attach sharing info: l1 shares with s0 (the actual param)
        Set<SharingPair> sharingPairs = new HashSet<>();
        sharingPairs.add(new SharingPair("l1", "s0"));

        CallInstruction call = new CallInstruction("Foo.bar():void");
        call.addAnalysisResult(Constants.ANALYSIS_RESULT_SHARING_PAIRS, sharingPairs);

        // Neither s0 nor l1 is cyclic before the call
        assertFalse("s0 should NOT be cyclic before call", state.isPossiblyCyclic("s0"));
        assertFalse("l1 should NOT be cyclic before call", state.isPossiblyCyclic("l1"));

        CyclicityAbstractInterpreter.execute(call, state, "test");

        // l1 shares with the actual s0 → SE step must mark l1 as possibly cyclic
        assertTrue("l1 must become possibly cyclic after call (SE step unconditional)",
                state.isPossiblyCyclic("l1"));
    }

    /**
     * GAP 2: getfield of a known-primitive field on a cyclic object must yield
     * a non-cyclic result (primitives cannot form cyclic structures).
     */
    public void testGetFieldNonCyclicTypeNotMarkedCyclic() {
        CyclicityState state = new CyclicityState();
        // l0 is possibly cyclic
        state.addPossiblyCyclic("l0");
        state.pushToStack("s0");
        state.addPossiblyCyclic("s0");

        // GETFIELD of a primitive field on a cyclic object — result must be non-cyclic
        GetFieldInstruction getField = new GetFieldInstruction("size", "prim");
        CyclicityAbstractInterpreter.execute(getField, state, "test");

        String resultVar = state.getStackVariables().get(0);
        assertFalse("Result of getfield on primitive field must NOT be possibly cyclic",
                state.isPossiblyCyclic(resultVar));
    }

    /**
     * GAP 2 (NC_τ reference type): getfield of a String-typed field on a cyclic object
     * must yield a non-cyclic result. String is in NC_τ (Definition 9, Rossignoli & Spoto
     * VMCAI 2006) — it cannot appear in cyclic heap structures.
     */
    public void testGetFieldStringTypeNotMarkedCyclic() {
        CyclicityState state = new CyclicityState();
        state.addPossiblyCyclic("l0");
        state.pushToStack("s0");
        state.addPossiblyCyclic("s0");

        GetFieldInstruction getField = new GetFieldInstruction("label", "String");
        CyclicityAbstractInterpreter.execute(getField, state, "test");

        String resultVar = state.getStackVariables().get(0);
        assertFalse("Result of getfield on String field must NOT be possibly cyclic (String is NC_τ)",
                state.isPossiblyCyclic(resultVar));
    }

    /**
     * GAP 2 negative: getfield of a reference-typed field on a cyclic object MUST yield
     * a possibly-cyclic result when the field type is not in NC_τ.
     */
    public void testGetFieldReferenceTypeMarkedCyclic() {
        CyclicityState state = new CyclicityState();
        state.addPossiblyCyclic("l0");
        state.pushToStack("s0");
        state.addPossiblyCyclic("s0");

        GetFieldInstruction getField = new GetFieldInstruction("next", "ref");
        CyclicityAbstractInterpreter.execute(getField, state, "test");

        String resultVar = state.getStackVariables().get(0);
        assertTrue("Result of getfield on reference field of a cyclic object MUST be possibly cyclic",
                state.isPossiblyCyclic(resultVar));
    }

    /**
     * GAP 1 baseline: after a NEW instruction, the result must not be in the
     * possibly-cyclic set (a freshly allocated object has no cycles).
     */
    public void testNewObjectIsNeverCyclic() {
        CyclicityState state = new CyclicityState();
        CyclicityAbstractInterpreter.execute(new NewInstruction("Node"), state, "test");

        String newVar = state.getStackVariables().get(0);
        assertFalse("Freshly allocated object must NOT be possibly cyclic",
                state.isPossiblyCyclic(newVar));
    }

    /**
     * NC_τ filter: a local variable declared as int (in NC_τ) must NOT be marked
     * possibly cyclic by the SE step of a method call, even when it shares with an actual.
     */
    public void testCallDoesNotMarkNonCyclicTypeVarCyclic() {
        CyclicityState state = new CyclicityState();
        state.setLocalType("l1", "int");
        state.pushToStack("s0");

        Set<SharingPair> sharingPairs = new HashSet<>();
        sharingPairs.add(new SharingPair("l1", "s0"));

        CallInstruction call = new CallInstruction("Foo.bar():void");
        call.addAnalysisResult(Constants.ANALYSIS_RESULT_SHARING_PAIRS, sharingPairs);

        CyclicityAbstractInterpreter.execute(call, state, "test");

        assertFalse("l1 (type int, in NC_τ) must NOT become possibly cyclic after call",
                state.isPossiblyCyclic("l1"));
    }

    /**
     * NC_τ filter negative: a local variable declared as a reference type (not in NC_τ) MUST
     * be marked possibly cyclic by the SE step when it shares with an actual.
     */
    public void testCallMarksCyclicForReferenceTypeVar() {
        CyclicityState state = new CyclicityState();
        state.setLocalType("l1", "Sharing");
        state.pushToStack("s0");

        Set<SharingPair> sharingPairs = new HashSet<>();
        sharingPairs.add(new SharingPair("l1", "s0"));

        CallInstruction call = new CallInstruction("Foo.bar():void");
        call.addAnalysisResult(Constants.ANALYSIS_RESULT_SHARING_PAIRS, sharingPairs);

        CyclicityAbstractInterpreter.execute(call, state, "test");

        assertTrue("l1 (type Sharing, not in NC_τ) must become possibly cyclic after call",
                state.isPossiblyCyclic("l1"));
    }

    /**
     * CyclicityState.forMethodEntry parses the method signature correctly:
     * l0 (this) has no type set; l1 gets the declared parameter type.
     */
    public void testForMethodEntryPopulatesLocalTypes() {
        CyclicityState state = CyclicityState.forMethodEntry("(Sharing):void");

        assertNull("l0 (this) must have no declared type set", state.getLocalType("l0"));
        assertEquals("l1 must have declared type Sharing", "Sharing", state.getLocalType("l1"));
        assertNull("l2 must have no declared type (only one param)", state.getLocalType("l2"));
    }

    /**
     * CyclicityState.forMethodEntry for a method with a primitive parameter sets NC_τ membership
     * correctly: int is in NC_τ, so a call can no longer spuriously mark that local cyclic.
     */
    public void testForMethodEntryWithPrimitiveParam() {
        CyclicityState state = CyclicityState.forMethodEntry("(int):void");
        assertEquals("l1 must have declared type int", "int", state.getLocalType("l1"));

        // Simulate a call: l1 shares with the actual s0
        state.pushToStack("s0");
        Set<SharingPair> sharingPairs = new HashSet<>();
        sharingPairs.add(new SharingPair("l1", "s0"));
        CallInstruction call = new CallInstruction("Foo.bar():void");
        call.addAnalysisResult(Constants.ANALYSIS_RESULT_SHARING_PAIRS, sharingPairs);

        CyclicityAbstractInterpreter.execute(call, state, "test");

        assertFalse("l1 (int, NC_τ) must NOT be marked possibly cyclic", state.isPossiblyCyclic("l1"));
    }
}
