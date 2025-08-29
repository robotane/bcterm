package fr.univreunion.bcterm.analysis.aliasing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.junit.Test;

import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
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

    private static boolean containsVar(AliasingState aliases, int component, String name) {
        return aliases.getAliases(component).contains(AliasExpression.var(name));
    }
}
