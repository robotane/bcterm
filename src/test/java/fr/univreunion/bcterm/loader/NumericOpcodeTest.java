package fr.univreunion.bcterm.loader;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Category-2 numeric opcodes (long/double/float constants, conversions and wide
 * comparisons) used to flag a method UNSUPPORTED. They are now modelled, so a
 * method built entirely from them loads with a body and no unsupported flag.
 */
public class NumericOpcodeTest {

    private Method load(String name) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/NumericTerm.class");
        assumeTrue("NumericTerm.class must exist (run mvn compile first)", f.isFile());
        Program p = ClassFileImporter.fromFile(f);
        for (Method m : p.getMethods().values()) {
            if (m.getName().equals(name)) return m;
        }
        return null;
    }

    @Test
    public void longCounterLoopIsModelled() throws Exception {
        Method countdown = load("countdown");
        assertNotNull("countdown must be loaded", countdown);
        assertFalse("lconst/lsub/lcmp must no longer be unsupported", countdown.isUnsupported());
        assertNotNull("countdown must have a body", countdown.getStartBlock());
    }

    @Test
    public void conversionsAndWideCompareAreModelled() throws Exception {
        Method scale = load("scale");
        assertNotNull("scale must be loaded", scale);
        assertFalse("i2l/l2d/d2i/dcmpg must no longer be unsupported", scale.isUnsupported());
        assertNotNull("scale must have a body", scale.getStartBlock());
    }
}
