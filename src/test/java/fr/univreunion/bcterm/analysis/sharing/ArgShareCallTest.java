package fr.univreunion.bcterm.analysis.sharing;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.util.List;

import org.junit.BeforeClass;
import org.junit.Test;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Audit U6 — actual↔actual sharing across a call. A callee may link two reference
 * parameters through the heap (e.g. {@code void link(Node x, Node y){ x.next = y; }}),
 * so after the call the caller's two arguments may share. The analysis previously
 * linked only the call result (and a constructor's receiver) to the actuals; a
 * {@code void} or primitive-returning callee added no result, so two reference
 * arguments were left wrongly disjoint — unsound for the downstream
 * {@code localUnchanged} / field-write-growth reasoning that the path-length
 * builder relies on.
 *
 * <p>Fixture {@link fr.univreunion.bcterm.examples.ArgShare}: {@code caller} calls
 * the void linker {@code link(a, b)}; afterwards {@code a} and {@code b} must
 * share.
 */
public class ArgShareCallTest {

    private static Program program;

    @BeforeClass
    public static void loadProgram() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/ArgShare.class");
        assumeTrue("ArgShare.class must exist (run mvn compile first)", f.exists());
        program = ClassFileImporter.fromFile(f);
    }

    @Test
    public void voidCallLinksReferenceActuals() {
        Method caller = program.getMethod("caller");
        BytecodeSharingAnalysis.Result result = BytecodeSharingAnalysis.analyze(caller, 2);

        BasicBlock block = null;
        int callIdx = -1;
        outer:
        for (BasicBlock b : caller.getCfg().getBlocks()) {
            List<BytecodeInstruction> ins = b.getInstructions();
            for (int i = 0; i < ins.size(); i++) {
                if (ins.get(i) instanceof CallInstruction
                        && "link".equals(((CallInstruction) ins.get(i)).getMethodName())) {
                    block = b;
                    callIdx = i;
                    break outer;
                }
            }
        }
        assertTrue("the void link(a, b) call must be present", block != null);

        // The two reference actuals sit on the operand stack (s0, s1) at the call.
        Sh before = result.before(block, callIdx);
        Sh after = result.after(block, callIdx);
        assertFalse("the actuals are disjoint before the call", before.contains("s0", "s1"));
        assertTrue("a void callee may link its two reference actuals — they must share after the call",
                after.contains("s0", "s1"));
    }
}
