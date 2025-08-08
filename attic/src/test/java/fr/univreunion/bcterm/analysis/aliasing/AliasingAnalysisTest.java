package fr.univreunion.bcterm.analysis.aliasing;

import fr.univreunion.bcterm.jvm.instruction.CallInstruction;
import fr.univreunion.bcterm.jvm.instruction.GetFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import fr.univreunion.bcterm.jvm.instruction.PutFieldInstruction;
import junit.framework.TestCase;

public class AliasingAnalysisTest extends TestCase {

    /**
     * GAP 1: after LOAD(0) then GETFIELD("next"), the stack top should alias
     * "l0.next" (expression alias propagation).
     */
    public void testGetFieldProducesExpressionAlias() {
        AliasingState state = new AliasingState();

        // LOAD(0): push s0, alias l0 <-> s0
        AliasingAbstractInterpreter.execute(new LoadInstruction(0), state, "test");
        // Stack: [s0], aliases: {(l0, s0)}

        // GETFIELD("next"): pop s0 (receiver), push s0 (result), add "l0.next" alias
        AliasingAbstractInterpreter.execute(new GetFieldInstruction("next"), state, "test");
        // Stack: [s0], aliases should contain (s0, "l0.next")

        String stackTop = state.getStackVariables().get(0);
        assertTrue("Stack top should alias l0.next",
                state.getAliasesOf(stackTop).contains("l0.next"));
    }

    /**
     * GAP 2: after establishing alias l0.next via getfield, a PUTFIELD("next") on
     * l0 must remove the "l0.next" expression alias (it is now stale).
     */
    public void testPutFieldInvalidatesFieldExpressionAlias() {
        AliasingState state = new AliasingState();

        // Set up: load l0, getfield next → s0 aliases "l0.next"
        AliasingAbstractInterpreter.execute(new LoadInstruction(0), state, "test");
        AliasingAbstractInterpreter.execute(new GetFieldInstruction("next"), state, "test");

        // Confirm the expression alias exists
        String resultVar = state.getStackVariables().get(0);
        assertTrue("Expression alias l0.next should exist before putfield",
                state.getAliasesOf(resultVar).contains("l0.next"));

        // Store result into l1, then load l0 and a value to do putfield
        fr.univreunion.bcterm.jvm.instruction.StoreInstruction store =
                new fr.univreunion.bcterm.jvm.instruction.StoreInstruction(1);
        AliasingAbstractInterpreter.execute(store, state, "test");

        // Now: load l0 (receiver), load l2 (value to store), then putfield "next"
        AliasingAbstractInterpreter.execute(new LoadInstruction(0), state, "test"); // s0 = l0
        AliasingAbstractInterpreter.execute(new LoadInstruction(2), state, "test"); // s1 = l2
        // Stack: [s0 (l0), s1 (l2)], then putfield "next"
        AliasingAbstractInterpreter.execute(new PutFieldInstruction("next"), state, "test");

        // All "*.next" expression aliases must now be gone
        for (AliasPair pair : state.getAliasPairs()) {
            assertFalse("No expression alias ending in .next should remain after putfield next",
                    pair.getVar1().endsWith(".next") || pair.getVar2().endsWith(".next"));
        }
    }

    /**
     * canBeAffected precision: a call passing l0 must NOT erase the expression
     * alias l2~"l1.next" because l1 does not alias any actual parameter.
     */
    public void testCallPreservesExpressionAliasOfUnrelatedLocal() {
        AliasingState state = new AliasingState();

        // l2 points to l1's next field (from a prior getfield chain)
        state.addAliasPair("l2", "l1.next");

        // Push l0 as the actual — l0 does NOT alias l1
        state.pushToStack("s0");
        state.addAliasPair("l0", "s0");

        CallInstruction call = new CallInstruction("Foo.bar():void");
        AliasingAbstractInterpreter.execute(call, state, "test");

        // l1 was not involved in the call — l2~l1.next must survive
        assertTrue("l2 must still alias l1.next when l1 is not an actual",
                state.areAliases("l2", "l1.next"));
    }

    /**
     * canBeAffected precision: a call passing l1 (which aliases s0) MUST erase
     * "l1.next" expression aliases because l1 is the root of a canBeAffected expression.
     */
    public void testCallRemovesExpressionAliasOfAffectedLocal() {
        AliasingState state = new AliasingState();

        // l2 points to l1's next field
        state.addAliasPair("l2", "l1.next");

        // Push l1 as the actual
        state.pushToStack("s0");
        state.addAliasPair("l1", "s0");

        CallInstruction call = new CallInstruction("Foo.bar():void");
        AliasingAbstractInterpreter.execute(call, state, "test");

        // l1 IS an actual — l1.next is canBeAffected and must be removed
        assertFalse("l2 must NOT alias l1.next when l1 is an actual",
                state.areAliases("l2", "l1.next"));
    }

    /**
     * GAP 3: a call that doesn't involve a specific local's aliases should not
     * erase simple variable aliases (only expression aliases are cleared).
     */
    public void testCallDoesNotEraseSafeAliases() {
        AliasingState state = new AliasingState();

        // l0 and l1 are aliases (e.g. both point to the same object)
        state.addAliasPair("l0", "l1");

        // Push l2 as the argument to a void call (load l2 → s0)
        AliasingAbstractInterpreter.execute(new LoadInstruction(2), state, "test");

        // Void call with no extra params (just receiver s0)
        CallInstruction call = new CallInstruction("Foo.bar():void");
        AliasingAbstractInterpreter.execute(call, state, "test");

        // l0 and l1 must still be aliases — the call only consumed s0 (l2's slot)
        assertTrue("l0 and l1 must remain aliases after call not touching them",
                state.areAliases("l0", "l1"));
    }
}
