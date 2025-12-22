package fr.univreunion.bcterm.program;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;

import org.junit.Test;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;

/**
 * Audit S3 — package-collision fail-safe. The importer identifies a method by its
 * SIMPLE declaring class name + name + signature, so two top-level classes with
 * the same simple name in different packages ({@code a/Foo}, {@code b/Foo})
 * collapse to one key. Without a guard the second {@code addMethod} silently
 * overwrites the first, so a call to {@code Foo.m} could resolve to the wrong body
 * (unsound: a false YES if the evicted body diverges). {@link Program#addMethod}
 * now degrades safely by marking BOTH colliding methods unsupported (→ UNKNOWN).
 */
public class PackageCollisionTest {

    private static Method fooMethod(BytecodeInstruction... body) {
        CFG cfg = new CFG();
        cfg.addBlock(new BasicBlock(1, new ArrayList<BytecodeInstruction>(Arrays.asList(body))));
        Method m = new Method("m", "():void", cfg, TypeEnvironment.empty(), "void");
        m.setDeclaringClass("Foo");   // simpleClassName("a/Foo") == simpleClassName("b/Foo") == "Foo"
        return m;
    }

    @Test
    public void collidingSimpleClassNamesAreBothMarkedUnsupported() {
        Program p = new Program("P");
        Method fromPkgA = fooMethod();                       // would-be a/Foo.m
        Method fromPkgB = fooMethod(new IncInstruction(0, 1)); // would-be b/Foo.m (different body)
        p.addMethod(fromPkgA);
        assertFalse("first add: no collision yet", fromPkgA.isUnsupported());

        p.addMethod(fromPkgB);
        assertTrue("incumbent must be degraded on collision", fromPkgA.isUnsupported());
        assertTrue("newcomer must be degraded on collision", fromPkgB.isUnsupported());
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
