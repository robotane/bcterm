package fr.univreunion.bcterm.loader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * {@code invokedynamic} support. A lambda / method reference compiles to an
 * {@code invokedynamic} bootstrapped by {@code LambdaMetafactory}; the opcode used
 * to flag the enclosing method UNSUPPORTED. It is now modelled as a synthetic
 * static call ({@code $Indy.<name>(...)}) that pops the captured operands and pushes
 * the closure — terminating and unresolvable (open-world), so {@code LambdaTerm.sumLoop}
 * loads with a body and is analysable.
 */
public class IndyOpcodeTest {

    private Program program() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/LambdaTerm.class");
        assumeTrue("LambdaTerm.class must exist (run mvn compile first)", f.isFile());
        return ClassFileImporter.fromFile(f);
    }

    private Method find(Program p, String name) {
        for (Method m : p.getMethods().values()) {
            if (m.getName().equals(name)) return m;
        }
        return null;
    }

    @Test
    public void lambdaMethodIsModelled() throws Exception {
        Program p = program();
        Method sumLoop = find(p, "sumLoop");
        assertNotNull("sumLoop must be loaded", sumLoop);
        assertFalse("invokedynamic must no longer be unsupported", sumLoop.isUnsupported());
        assertNotNull("sumLoop must have a body", sumLoop.getStartBlock());

        // The lambda body itself is loaded and analysed as its own method.
        assertNotNull("the synthetic lambda body must be loaded", find(p, "lambda$sumLoop$0"));
    }

    @Test
    public void invokedynamicBecomesASyntheticUnresolvableCall() throws Exception {
        Program p = program();
        Method sumLoop = find(p, "sumLoop");
        assertNotNull(sumLoop);

        // The first block holds the indy, modelled as a static call to the unresolvable
        // "$Indy" owner (so it is an open-world terminating call, not a divergent one).
        BasicBlock entry = sumLoop.getStartBlock();
        CallInstruction indy = null;
        for (BytecodeInstruction instr : entry.getInstructions()) {
            if (instr instanceof CallInstruction
                    && ((CallInstruction) instr).getImplementationClasses().contains("$Indy")) {
                indy = (CallInstruction) instr;
                break;
            }
        }
        assertNotNull("the lambda invokedynamic must be modelled as a $Indy call", indy);
        assertEquals("invokedynamic has no receiver — it must be static", true, indy.isStatic());
    }
}
