package fr.univreunion.bcterm.analysis.sharing;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.List;

import org.junit.BeforeClass;
import org.junit.Test;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

public class BytecodeSharingAnalysisTest {

    private static Program program;

    @BeforeClass
    public static void loadProgram() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/Sharing.class");
        assertTrue("Sharing.class must exist (run mvn compile first)", f.exists());
        program = ClassFileImporter.fromFile(f);
    }

    @Test
    public void cyclicFieldWriteCreatesExpectedSharing() {
        Method mainCycle = program.getMethod("main_cycle");
        BasicBlock block = blockWithGetfieldThenPutfield(mainCycle);
        int putfield = putfieldIndex(block);

        BytecodeSharingAnalysis.Result result =
                BytecodeSharingAnalysis.analyze(mainCycle, 1);

        Sh before = result.before(block, putfield);
        Sh after = result.after(block, putfield);

        assertFalse(before.contains("s2", "t0"));
        assertTrue("e.next.next = e must share the receiver field target with e",
                after.contains("s2", "t0"));
    }

    @Test
    public void putfieldExposesAffectedVariables() {
        Method expand = program.getMethod("expand");
        BasicBlock loopBody = expandLoopBody(expand);
        int putfield = putfieldIndex(loopBody);

        BytecodeSharingAnalysis.Result result =
                BytecodeSharingAnalysis.analyze(expand, 2);

        assertTrue(result.fieldWriteAffected(loopBody, putfield).contains("l1"));
        assertTrue(result.fieldWriteAffected(loopBody, putfield).contains("s0"));
    }

    private static BasicBlock blockWithGetfieldThenPutfield(Method method) {
        for (BasicBlock block : method.getCfg().getBlocks()) {
            if (!getfieldIndexes(block).isEmpty() && putfieldIndex(block) >= 0) {
                return block;
            }
        }
        throw new AssertionError("main_cycle e.next.next = e block not found");
    }

    private static BasicBlock expandLoopBody(Method method) {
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
}
