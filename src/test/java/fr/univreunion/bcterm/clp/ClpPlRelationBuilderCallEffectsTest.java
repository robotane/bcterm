package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import org.junit.Test;

import fr.univreunion.bcterm.analysis.aliasing.AliasExpression;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;
import fr.univreunion.bcterm.analysis.sharing.Sh;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.program.TypeEnvironment;

public class ClpPlRelationBuilderCallEffectsTest {

    @Test
    public void extractsModifiedParamsSharingAndDefiniteAliasesForExtendPL() {
        Program program = new Program("P");
        Method callee = method("callee", new BasicBlock(1,
                Arrays.asList(new StoreInstruction(0))));
        Method caller = method("caller", new BasicBlock(1,
                Arrays.asList(new CallInstruction("P.callee():void"))));
        program.addMethod(callee);
        program.addMethod(caller);

        Sh sharing = Sh.pair("l0", "s1").union(Sh.pair("s0", "s1"));
        AliasingState aliases = AliasingState.of(Arrays.asList(
                set(AliasExpression.var("s1")),
                set(AliasExpression.var("s1")),
                set(AliasExpression.var("l0"), AliasExpression.var("s0"))));

        ClpPlRelationBuilder.CallEffectData data =
                ClpPlRelationBuilder.callEffectData(caller,
                        new CallInstruction("P.callee():void"),
                        sharing, aliases, 1, 2);

        assertEquals(setInt(0), data.modifiedParams);
        assertEquals(setInt(0), data.localShares);
        assertEquals(setInt(0), data.stackShares);
        assertEquals(Integer.valueOf(0), data.localAliases.get(Integer.valueOf(0)));
        assertEquals(Integer.valueOf(0), data.stackAliases.get(Integer.valueOf(0)));
    }

    private static Method method(String name, BasicBlock block) {
        CFG cfg = new CFG();
        cfg.addBlock(block);
        return new Method(name, "():void", cfg, TypeEnvironment.empty(), "void");
    }

    private static Set<AliasExpression> set(AliasExpression... values) {
        return new LinkedHashSet<AliasExpression>(Arrays.asList(values));
    }

    private static Set<Integer> setInt(Integer... values) {
        return new LinkedHashSet<Integer>(Arrays.asList(values));
    }
}
