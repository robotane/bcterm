package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.BeforeClass;
import org.junit.Test;

import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Virtual dispatch via Class Hierarchy Analysis (Ex8). A virtual call must be
 * resolved to EVERY concrete override its receiver's static type admits, not to
 * the single (often abstract, body-less) declared method — otherwise a possibly
 * diverging implementation is silently dropped and the caller is unsoundly proved
 * terminating.
 *
 * <p>Fixture {@link fr.univreunion.bcterm.examples.VirtualDiverge}: {@code total}
 * walks a {@code Shape[]} calling {@code sides()}, dispatched to {@code Quad}
 * (terminates) or {@code Bad} (diverges).
 */
public class VirtualDispatchTest {

    private static Program program;
    // Identity is the fully-qualified INTERNAL name (audit B.1): the class is read
    // from the bytecode (cn.name), not the jar entry name, so it carries its package.
    private static final String PKG = "fr/univreunion/bcterm/examples/";
    private static final String SHAPE = PKG + "VirtualDiverge$Shape";
    private static final String QUAD  = PKG + "VirtualDiverge$Quad";
    private static final String BAD   = PKG + "VirtualDiverge$Bad";

    @BeforeClass
    public static void loadFixture() throws Exception {
        File dir = new File("target/classes/fr/univreunion/bcterm/examples");
        File[] classes = dir.listFiles((d, n) -> n.startsWith("VirtualDiverge") && n.endsWith(".class"));
        assumeTrue("VirtualDiverge classes must exist (run mvn compile first)",
                classes != null && classes.length >= 4);
        File jar = File.createTempFile("bcterm-vdispatch-", ".jar");
        jar.deleteOnExit();
        try (JarOutputStream out = new JarOutputStream(new FileOutputStream(jar))) {
            for (File c : classes) {
                out.putNextEntry(new JarEntry(c.getName()));
                try (InputStream in = new FileInputStream(c)) {
                    byte[] buf = new byte[8192];
                    int r;
                    while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                }
                out.closeEntry();
            }
        }
        program = ClassFileImporter.fromFile(jar);
    }

    /** The loaded hierarchy is recorded: Quad/Bad are subtypes of Shape. */
    @Test
    public void hierarchyIsRecorded() {
        assertTrue(program.isSubtype(QUAD, SHAPE));
        assertTrue(program.isSubtype(BAD, SHAPE));
        assertTrue("a class is its own subtype", program.isSubtype(SHAPE, SHAPE));
        assertFalse(program.isSubtype(SHAPE, QUAD));
    }

    /** CHA enumerates BOTH concrete overrides of sides(), never the abstract one. */
    @Test
    public void chaEnumeratesEveryConcreteOverride() {
        String sig = sidesSignature();
        List<Method> impls = program.concreteImplementations(SHAPE, "sides", sig);
        List<String> classes = new ArrayList<>();
        for (Method m : impls) classes.add(m.getDeclaringClass());
        assertTrue("Quad.sides must be a dispatch target: " + classes,
                classes.contains(QUAD));
        assertTrue("Bad.sides must be a dispatch target: " + classes,
                classes.contains(BAD));
        assertFalse("the abstract Shape.sides has no body and is not a target",
                classes.contains(SHAPE));
        assertEquals("exactly the two concrete overrides", 2, impls.size());
    }

    /**
     * Soundness wiring: the exported CLP routes the virtual call's divergent clause
     * to BOTH concrete overrides — so {@code Bad.sides}'s divergence is kept on
     * {@code total}'s loop (resolving to the abstract sink would drop it).
     */
    @Test
    public void exportRoutesDivergenceToBothOverrides() {
        String clp = ClpPlExporter.export(program);
        assertTrue("total must dispatch to Quad.sides", clp.contains("Quad_sides"));
        assertTrue("total must dispatch to Bad.sides (the diverging impl)",
                clp.contains("Bad_sides"));
    }

    private static String sidesSignature() {
        for (Method m : program.getMethods().values()) {
            if (m.getName().equals("sides") && m.getDeclaringClass().equals(QUAD)) {
                return m.getSignature();
            }
        }
        throw new IllegalStateException("Quad.sides not loaded");
    }
}
