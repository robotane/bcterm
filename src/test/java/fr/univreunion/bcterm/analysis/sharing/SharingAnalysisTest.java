package fr.univreunion.bcterm.analysis.sharing;

import fr.univreunion.bcterm.jvm.instruction.CallInstruction;
import fr.univreunion.bcterm.jvm.instruction.GetFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import junit.framework.TestCase;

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
