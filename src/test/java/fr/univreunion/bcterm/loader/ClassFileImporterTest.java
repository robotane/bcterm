package fr.univreunion.bcterm.loader;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Parser regression tests: verify that {@link ClassFileImporter} can load the
 * compiled example classes without error and produce non-empty Programs.
 *
 * <p>Tests run against the .class files produced by {@code mvn compile}; the
 * files are expected at {@code target/classes/fr/univreunion/bcterm/examples/}.
 */
public class ClassFileImporterTest {

    private static final String BASE =
            "target/classes/fr/univreunion/bcterm/examples/";

    // -----------------------------------------------------------------------
    // LinkedList
    // -----------------------------------------------------------------------

    @Test
    public void testLinkedList_loads() throws Exception {
        File f = new File(BASE + "LinkedList.class");
        assertTrue("LinkedList.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        assertNotNull(p);
        assertFalse("Program must have at least one method", p.getMethods().isEmpty());
    }

    @Test
    public void testLinkedList_hasExpectedMethods() throws Exception {
        File f = new File(BASE + "LinkedList.class");
        org.junit.Assume.assumeTrue(f.exists());
        Program p = ClassFileImporter.fromFile(f);
        // LinkedList.java defines: getValue, getNext, size, append, main
        boolean foundSize   = p.getMethods().containsKey("size");
        boolean foundAppend = p.getMethods().containsKey("append");
        assertTrue("LinkedList program should contain 'size'",   foundSize);
        assertTrue("LinkedList program should contain 'append'", foundAppend);
    }

    @Test
    public void testLinkedList_cfgsNonEmpty() throws Exception {
        File f = new File(BASE + "LinkedList.class");
        org.junit.Assume.assumeTrue(f.exists());
        Program p = ClassFileImporter.fromFile(f);
        for (Method m : p.getMethods().values()) {
            assertFalse("CFG of '" + m.getName() + "' must not be empty",
                    m.getCfg().getBlocks().isEmpty());
        }
    }

    // -----------------------------------------------------------------------
    // Nested-companion loading (single-class artefact fix)
    // -----------------------------------------------------------------------

    /**
     * Loading a single {@code .class} must also pull in its nested companions
     * ({@code Outer$Inner.class}) beside it, so a call to a nested method is an
     * in-program callee rather than an open-world one. Without this, a single-class
     * run treats e.g. {@code ListWalkProbe$Node.recv()} as an unknown library callee
     * and conservatively havocs the receiver's path length, diverging from the
     * whole-jar view. {@code ListWalkProbe} declares the nested {@code Node} with a
     * {@code recv()} method.
     */
    @Test
    public void testNestedCompanion_isLoadedWithOuter() throws Exception {
        File f = new File(BASE + "ListWalkProbe.class");
        org.junit.Assume.assumeTrue("ListWalkProbe.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        assertTrue("loading ListWalkProbe.class must also load nested Node.recv()",
                p.getMethods().containsKey("recv"));
    }

    // -----------------------------------------------------------------------
    // Sharing
    // -----------------------------------------------------------------------

    @Test
    public void testSharing_loads() throws Exception {
        File f = new File(BASE + "Sharing.class");
        assertTrue("Sharing.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        assertNotNull(p);
        assertFalse("Program must have at least one method", p.getMethods().isEmpty());
    }

    @Test
    public void testSharing_hasExpandMethod() throws Exception {
        File f = new File(BASE + "Sharing.class");
        org.junit.Assume.assumeTrue(f.exists());
        Program p = ClassFileImporter.fromFile(f);
        assertTrue("Sharing program should contain 'expand'",
                p.getMethods().containsKey("expand"));
    }

    @Test
    public void testSharing_cfgsNonEmpty() throws Exception {
        File f = new File(BASE + "Sharing.class");
        org.junit.Assume.assumeTrue(f.exists());
        Program p = ClassFileImporter.fromFile(f);
        for (Method m : p.getMethods().values()) {
            assertFalse("CFG of '" + m.getName() + "' must not be empty",
                    m.getCfg().getBlocks().isEmpty());
        }
    }
}
