package fr.univreunion.bcterm.loader;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Operand-stack shuffle and negation opcodes. {@code ineg} (negation) and the
 * dup-with-burial family used to flag a method UNSUPPORTED. They are now modelled:
 * {@code swap}/{@code dup_x1} directly, the category-2-ambiguous {@code dup2}/
 * {@code dup_x2}/{@code dup2_x1}/{@code dup2_x2} resolved from verifier frame sizes
 * into element-level shuffles. {@code ShuffleTerm.chainAssign} (a chained array
 * assignment) compiles to a {@code dup_x2}.
 */
public class ShuffleOpcodeTest {

    private Method load(String name) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/ShuffleTerm.class");
        assumeTrue("ShuffleTerm.class must exist (run mvn compile first)", f.isFile());
        Program p = ClassFileImporter.fromFile(f);
        for (Method m : p.getMethods().values()) {
            if (m.getName().equals(name)) return m;
        }
        return null;
    }

    @Test
    public void chainedAssignDupX2IsModelled() throws Exception {
        Method m = load("chainAssign");
        assertNotNull("chainAssign must be loaded", m);
        assertFalse("dup_x2 must resolve to an element shuffle, not stay unsupported",
                m.isUnsupported());
        assertNotNull("chainAssign must have a body", m.getStartBlock());
    }

    @Test
    public void negationIsModelled() throws Exception {
        Method m = load("negate");
        assertNotNull("negate must be loaded", m);
        assertFalse("ineg must no longer be unsupported", m.isUnsupported());
        assertNotNull("negate must have a body", m.getStartBlock());
    }
}
