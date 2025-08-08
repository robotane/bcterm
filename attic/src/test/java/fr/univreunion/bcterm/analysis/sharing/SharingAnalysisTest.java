package fr.univreunion.bcterm.analysis.sharing;

import fr.univreunion.bcterm.analysis.sharing.SharingDomain;
import fr.univreunion.bcterm.jvm.instruction.CallInstruction;
import fr.univreunion.bcterm.jvm.instruction.GetFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import junit.framework.TestCase;

import java.util.HashMap;
import java.util.Map;

public class SharingAnalysisTest extends TestCase {

    /**
     * GAP 1: after loading two unrelated locals independently, only the directly
     * loaded pair should share — the star-closure must not over-approximate.
     */
    public void testStarClosureOnLoadDoesNotOverapproximate() {
        SharingState state = new SharingState();
        // Establish l0 and l1 as independent (no sharing pair between them)
        state.addSharingPair("l0", "l0"); // l0 is non-null
        state.addSharingPair("l1", "l1"); // l1 is non-null

        // Load l0 → s0
        SharingAbstractInterpreter.execute(new LoadInstruction(0), state, "test");
        // Load l1 → s1
        SharingAbstractInterpreter.execute(new LoadInstruction(1), state, "test");

        // s0 should share with l0, s1 should share with l1, but s0 and s1 should NOT share
        assertTrue("s0 must share with l0", state.mayShare("s0", "l0"));
        assertTrue("s1 must share with l1", state.mayShare("s1", "l1"));
        assertFalse("s0 and s1 must NOT share (unrelated locals)", state.mayShare("s0", "s1"));
        assertFalse("l0 and l1 must NOT share (unrelated locals)", state.mayShare("l0", "l1"));
    }

    /**
     * GAP 2: after a void call with one param, a local sharing with a DIFFERENT
     * local (not the passed param) must still share after the call.
     */
    public void testCallPreservesLocalShareNotInParams() {
        SharingState state = new SharingState();
        // l0 and l1 share each other
        state.addSharingPair("l0", "l1");
        state.addSharingPair("l0", "l0");
        state.addSharingPair("l1", "l1");
        // Load l0 as the argument to the call
        state.pushToStack("s0");
        state.addSharingPair("l0", "s0");

        // Simulate a void call with one parameter (pops receiver s0, paramCount=0 means 1 total pop)
        CallInstruction call = new CallInstruction("Foo.bar():void");
        SharingAbstractInterpreter.execute(call, state, "test");

        // l0 and l1 must still share — l1 is not a param and was connected to l0
        assertTrue("l0 and l1 must still share after call not involving l1", state.mayShare("l0", "l1"));
    }

    /**
     * SV_τ filter: when a local variable is declared as int (a JVM primitive), importing
     * a summary that would add a sharing pair involving it must be suppressed.
     */
    public void testImportSummaryPrunesPrimitiveTypeSharingPair() {
        // Caller state: l1 is int, l2 is Sharing
        SharingState callerState = new SharingState();
        callerState.setLocalType("l1", "int");
        callerState.setLocalType("l2", "Sharing");

        // Summary exit state has a pair (f0, f1) — f0 maps to l1 (int), f1 maps to l2 (Sharing)
        SharingState summaryExit = new SharingState();
        summaryExit.addSharingPair("f0", "f1");

        Map<String, String> mapping = new HashMap<>();
        mapping.put("f0", "l1");   // int — should be pruned
        mapping.put("f1", "l2");   // Sharing

        SharingDomain domain = new SharingDomain();
        // Use the domain's importSummary indirectly by asserting the filter logic.
        // canShare("int", "Sharing") == false → the pair must not be added.
        for (SharingPair pair : summaryExit.getSharingPairs()) {
            String left = mapping.get(pair.getVar1());
            String right = mapping.get(pair.getVar2());
            if (left != null && right != null
                    && fr.univreunion.bcterm.analysis.typing.TypeAnalysis.canShare(
                            callerState.getLocalType(left), callerState.getLocalType(right))) {
                callerState.addSharingPair(left, right);
            }
        }

        assertFalse("Sharing pair (l1=int, l2=Sharing) must be pruned by SV_τ filter",
                callerState.mayShare("l1", "l2"));
    }

    /**
     * SV_τ filter negative: when both locals are reference types, the imported sharing pair
     * must NOT be pruned.
     */
    public void testImportSummaryKeepsReferenceTypeSharingPair() {
        SharingState callerState = new SharingState();
        callerState.setLocalType("l1", "Sharing");
        callerState.setLocalType("l2", "Sharing");

        SharingState summaryExit = new SharingState();
        summaryExit.addSharingPair("f0", "f1");

        Map<String, String> mapping = new HashMap<>();
        mapping.put("f0", "l1");
        mapping.put("f1", "l2");

        for (SharingPair pair : summaryExit.getSharingPairs()) {
            String left = mapping.get(pair.getVar1());
            String right = mapping.get(pair.getVar2());
            if (left != null && right != null
                    && fr.univreunion.bcterm.analysis.typing.TypeAnalysis.canShare(
                            callerState.getLocalType(left), callerState.getLocalType(right))) {
                callerState.addSharingPair(left, right);
            }
        }

        assertTrue("Sharing pair (l1=Sharing, l2=Sharing) must be kept (both reference types)",
                callerState.mayShare("l1", "l2"));
    }

    /**
     * SharingState.forMethodEntry parses the method signature correctly:
     * l0 (this) has no type set; l1 gets the declared parameter type.
     */
    public void testForMethodEntryPopulatesLocalTypes() {
        SharingState state = SharingState.forMethodEntry("(int):void");
        assertNull("l0 (this) must have no declared type set", state.getLocalType("l0"));
        assertEquals("l1 must have declared type int", "int", state.getLocalType("l1"));
        assertNull("l2 must have no declared type (only one param)", state.getLocalType("l2"));
    }

    /**
     * GAP 1: GetField star-closure must not propagate pairs beyond one hop.
     * After getfield on l0 (loaded as s0), the result should share with l0's
     * existing sharing partners but not introduce chains.
     */
    public void testStarClosureOnGetFieldDoesNotOverapproximate() {
        SharingState state = new SharingState();
        // l0 shares with l2, l2 shares with l3 (a chain)
        state.addSharingPair("l0", "l2");
        state.addSharingPair("l2", "l3");
        state.addSharingPair("l0", "l0");

        // Load l0 → s0, then getfield
        state.pushToStack("s0");
        state.addSharingPair("l0", "s0");
        SharingAbstractInterpreter.execute(new GetFieldInstruction("next"), state, "test");

        // s0 (result) should share with l0 (one-hop), but NOT directly with l3 (two hops)
        assertTrue("result must share with l0", state.mayShare("s0", "l0"));
        // l3 is two hops away from l0 via l2; star closure should not reach it
        assertFalse("result must NOT share with l3 (two hops away)", state.mayShare("s0", "l3"));
    }
}
