package fr.univreunion.bcterm.program;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;

import org.junit.Test;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;

/**
 * Audit S3 / B.1 — package-collision soundness. After B.1 the importer keys method
 * identity on the fully-qualified INTERNAL class name, so two top-level classes
 * with the same simple name in different packages ({@code a/Foo}, {@code b/Foo})
 * are distinct and COEXIST ({@link #crossPackageSameSimpleNameClassesCoexist}).
 * The earlier fail-safe in {@link Program#addMethod} remains as a tight defensive
 * net for the one residual: two methods that still produce the SAME identity key
 * (e.g. two overloads of one class differing only by a same-simple-name parameter
 * from different packages, which the simple signature collapses) are both marked
 * unsupported → UNKNOWN rather than silently overwriting
 * ({@link #collidingKeysAreBothMarkedUnsupported}).
 */
public class PackageCollisionTest {

    private static Method fooMethod(BytecodeInstruction... body) {
        CFG cfg = new CFG();
        cfg.addBlock(new BasicBlock(1, new ArrayList<BytecodeInstruction>(Arrays.asList(body))));
        Method m = new Method("m", "():void", cfg, TypeEnvironment.empty(), "void");
        m.setDeclaringClass("Foo");   // simpleClassName("a/Foo") == simpleClassName("b/Foo") == "Foo"
        return m;
    }

    /** Two methods that produce the SAME identity key (here both declared in "Foo")
     *  must both degrade to unsupported rather than one silently overwriting. */
    @Test
    public void collidingKeysAreBothMarkedUnsupported() {
        Program p = new Program("P");
        Method first  = fooMethod();
        Method second = fooMethod(new IncInstruction(0, 1));   // same key, different body
        p.addMethod(first);
        assertFalse("first add: no collision yet", first.isUnsupported());

        p.addMethod(second);
        assertTrue("incumbent must be degraded on collision", first.isUnsupported());
        assertTrue("newcomer must be degraded on collision", second.isUnsupported());
    }

    /** B.1: a/Foo.m and b/Foo.m have DISTINCT qualified identities, so they coexist
     *  and each resolves to its own body — no overwrite, no fail-safe degradation. */
    @Test
    public void crossPackageSameSimpleNameClassesCoexist() {
        Program p = new Program("P");
        Method a = fooMethod();                       a.setDeclaringClass("a/Foo");
        Method b = fooMethod(new IncInstruction(0, 1)); b.setDeclaringClass("b/Foo");
        p.addMethod(a);
        p.addMethod(b);

        assertFalse("a/Foo.m stays analysable", a.isUnsupported());
        assertFalse("b/Foo.m stays analysable", b.isUnsupported());
        assertEquals("both coexist in the program", 2, p.getMethods().size());
        assertSame("a/Foo resolves to its own body", a,
                p.resolve(Arrays.asList("a/Foo"), "m", "():void"));
        assertSame("b/Foo resolves to its own body", b,
                p.resolve(Arrays.asList("b/Foo"), "m", "():void"));
    }

    @Test
    public void overloadsWithDistinctSignaturesDoNotCollide() {
        Program p = new Program("P");
        Method noArg = fooMethod();
        CFG cfg = new CFG();
        cfg.addBlock(new BasicBlock(1, new ArrayList<BytecodeInstruction>()));
        Method intArg = new Method("m", "(int):void", cfg, TypeEnvironment.empty(), "void");
        intArg.setDeclaringClass("Foo");

        p.addMethod(noArg);
        p.addMethod(intArg);   // different signature -> different key -> no collision
        assertFalse(noArg.isUnsupported());
        assertFalse(intArg.isUnsupported());
    }
}
