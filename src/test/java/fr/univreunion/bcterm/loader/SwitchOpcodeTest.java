package fr.univreunion.bcterm.loader;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * {@code tableswitch}/{@code lookupswitch} support. Such a method used to be marked
 * UNSUPPORTED (an unmodelled opcode); it is now imported as a selector pop with a
 * CFG edge per case label plus the default.
 */
public class SwitchOpcodeTest {

    private Method load(String name) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/SwitchTerm.class");
        assumeTrue("SwitchTerm.class must exist (run mvn compile first)", f.isFile());
        Program p = ClassFileImporter.fromFile(f);
        for (Method m : p.getMethods().values()) {
            if (m.getName().equals(name)) return m;
        }
        return null;
    }

    /** A switch method is modelled (not flagged unsupported) and its block branches N-way. */
    @Test
    public void switchMethodIsModelledWithMultiwayBranch() throws Exception {
        Method classify = load("classify");
        assertNotNull("classify must be loaded", classify);
        assertFalse("a switch method must no longer be unsupported", classify.isUnsupported());
        assertNotNull("classify must have a body", classify.getStartBlock());

        boolean multiway = false;
        for (BasicBlock b : classify.getCfg().getBlocks()) {
            if (classify.getCfg().successorsOf(b).size() >= 3) {   // 2 cases + default
                multiway = true;
                break;
            }
        }
        assertTrue("the switch block must branch to every case + default", multiway);
    }

    /** The selector pop / branching does not corrupt the model of a diverging-case switch. */
    @Test
    public void switchWithDivergingCaseIsModelled() throws Exception {
        Method diverge = load("diverge");
        assertNotNull("diverge must be loaded", diverge);
        assertFalse("a switch method must no longer be unsupported", diverge.isUnsupported());
    }
}
