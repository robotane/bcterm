package fr.univreunion.bcterm.analysis.cyclicity;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.BeforeClass;
import org.junit.Test;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

public class BytecodeCyclicityAnalysisTest {

    private static Program program;

    @BeforeClass
    public static void loadProgram() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/Sharing.class");
        assertTrue("Sharing.class must exist (run mvn compile first)", f.exists());
        program = ClassFileImporter.fromFile(f);
    }

    @Test
    public void staticArrayInputIsInitiallyNonCyclic() {
        Method mainCycle = program.getMethod("main_cycle");
        BytecodeCyclicityAnalysis.Result result =
                BytecodeCyclicityAnalysis.analyze(mainCycle, 1);

        assertTrue(result.entryNC(mainCycle.getStartBlock()).contains("l0"));
    }

    @Test
    public void objectInputsAreUnknownWithoutCallContext() {
        Method expand = program.getMethod("expand");
        BytecodeCyclicityAnalysis.Result result =
                BytecodeCyclicityAnalysis.analyze(expand, 2);

        NC entry = result.entryNC(expand.getStartBlock());
        assertFalse(entry.contains("l0"));
        assertFalse(entry.contains("l1"));
    }

    @Test
    public void expandCursorGetfieldDependsOnReceiverContext() {
        Method expand = program.getMethod("expand");
        BasicBlock loopBody = loopBody(expand);
        int cursorGetfield = getfieldIndexes(loopBody).get(1).intValue();

        BytecodeCyclicityAnalysis.Result termContext =
                BytecodeCyclicityAnalysis.analyze(expand, 2, set(0, 1));
        BytecodeCyclicityAnalysis.Result cycleContext =
                BytecodeCyclicityAnalysis.analyze(expand, 2, set(1));

        assertTrue(termContext.before(loopBody, cursorGetfield).contains("l2"));
        assertFalse(cycleContext.before(loopBody, cursorGetfield).contains("l2"));
    }

    @Test
    public void putfieldReportsReceiverPathLengthsAsAffected() {
        Method expand = program.getMethod("expand");
        BasicBlock loopBody = loopBody(expand);
        int putfield = putfieldIndex(loopBody);

        BytecodeCyclicityAnalysis.Result result =
                BytecodeCyclicityAnalysis.analyze(expand, 2, set(0, 1));

        assertTrue(result.fieldWriteAffected(loopBody, putfield).contains("l1"));
    }

    private static BasicBlock loopBody(Method method) {
        for (BasicBlock block : method.getCfg().getBlocks()) {
            if (getfieldIndexes(block).size() == 2 && putfieldIndex(block) >= 0) {
                return block;
            }
        }
        throw new AssertionError("expand loop body not found");
    }

    private static List<Integer> getfieldIndexes(BasicBlock block) {
        List<Integer> result = new java.util.ArrayList<Integer>();
        List<BytecodeInstruction> instrs = block.getInstructions();
        for (int i = 0; i < instrs.size(); i++) {
            if (instrs.get(i) instanceof GetFieldInstruction) {
                result.add(Integer.valueOf(i));
            }
        }
        return result;
    }

    private static int putfieldIndex(BasicBlock block) {
        List<BytecodeInstruction> instrs = block.getInstructions();
        for (int i = 0; i < instrs.size(); i++) {
            if (instrs.get(i) instanceof PutFieldInstruction) return i;
        }
        return -1;
    }

    private static Set<Integer> set(Integer... indexes) {
        return new LinkedHashSet<Integer>(Arrays.asList(indexes));
    }
}
