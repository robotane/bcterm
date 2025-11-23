package fr.univreunion.bcterm.loader;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * {@code monitorenter}/{@code monitorexit} ({@code synchronized}) support: a method
 * with a synchronized block used to be flagged UNSUPPORTED; it is now modelled (the
 * lock reference is popped, no path-length effect).
 */
public class MonitorOpcodeTest {

    @Test
    public void synchronizedMethodIsModelled() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/SynchronizedTerm.class");
        assumeTrue("SynchronizedTerm.class must exist (run mvn compile first)", f.isFile());
        Program p = ClassFileImporter.fromFile(f);
        Method guarded = null;
        for (Method m : p.getMethods().values()) {
            if (m.getName().equals("guarded")) {
                guarded = m;
                break;
            }
        }
        assertNotNull("guarded must be loaded", guarded);
        assertFalse("a synchronized method must no longer be unsupported", guarded.isUnsupported());
        assertNotNull("guarded must have a body", guarded.getStartBlock());
    }
}
