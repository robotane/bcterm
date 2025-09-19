package fr.univreunion.bcterm.analysis.aliasing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.junit.Test;

import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.TypeEnvironment;

public class BytecodeAliasingAnalysisTest {

    @Test
    public void loadStoreAndDupPropagateDefiniteAliases() {
        BasicBlock block = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0),
                new StoreInstruction(1),
                new LoadInstruction(1),
                new DupInstruction()));
        CFG cfg = new CFG();
        cfg.addBlock(block);
        Method method = new Method("m", "():void", cfg, TypeEnvironment.empty(), "void");

        BytecodeAliasingAnalysis.Result result =
                BytecodeAliasingAnalysis.analyze(method, 1);

        AliasingState afterLoad = result.after(block, 0);
        assertEquals(2, afterLoad.size());
        assertTrue(containsVar(afterLoad, 0, "s0"));
        assertTrue(containsVar(afterLoad, 1, "l0"));

        AliasingState afterStore = result.after(block, 1);
        assertEquals(2, afterStore.size());
        assertTrue(containsVar(afterStore, 1, "l0"));

        AliasingState afterDup = result.after(block, 3);
        assertEquals(4, afterDup.size());
        assertTrue(containsVar(afterDup, 2, "s1"));
        assertTrue(containsVar(afterDup, 3, "s0"));
        assertTrue(containsVar(afterDup, 3, "l0"));
    }

    /**
     * Reassigning a local must KILL its previous alias (must-alias soundness):
     * after {@code l1 = l0} then {@code l1 = new}, l0 and l1 must NOT be aliased.
     * Regression for the bug where the reassigned local lingered in its old class
     * and {@code normalize} re-merged it (caused {@code cursor ≡ this} to survive
     * {@code cursor = cursor.next} at a loop head).
     */
    @Test
    public void storeKillsTheReassignedLocalsStaleAlias() {
        BasicBlock block = new BasicBlock(1, Arrays.asList(
                new LoadInstruction(0),        // push l0
                new StoreInstruction(1),       // l1 = l0   -> l0 ≡ l1
                new NewInstruction("Foo"),     // push a fresh object
                new StoreInstruction(1)));     // l1 = new  -> l0 ≢ l1
        CFG cfg = new CFG();
        cfg.addBlock(block);
        Method method = new Method("m", "():void", cfg, TypeEnvironment.empty(), "void");

        BytecodeAliasingAnalysis.Result result =
                BytecodeAliasingAnalysis.analyze(method, 2);

        AliasingState afterAlias = result.after(block, 1);   // l1 = l0
        assertTrue("l0 ≡ l1 after l1 = l0", containsVar(afterAlias, 0, "l1"));

        AliasingState afterReassign = result.after(block, 3); // l1 = new
        assertFalse("l0 must not alias l1 after l1 is reassigned",
                containsVar(afterReassign, 0, "l1"));
        assertFalse("l1 must not alias l0 after l1 is reassigned",
                containsVar(afterReassign, 1, "l0"));
    }

    private static boolean containsVar(AliasingState aliases, int component, String name) {
        return aliases.getAliases(component).contains(AliasExpression.var(name));
    }
}
