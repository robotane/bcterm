package fr.univreunion.bcterm.program;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.ArrayList;
import java.util.Arrays;

import org.junit.Test;

import fr.univreunion.bcterm.bytecode.BytecodeInstruction;

/**
 * Call resolution must distinguish a genuinely INHERITED method from a merely
 * same-signature method of an UNRELATED class. The earlier bare {@code name+sig}
 * fallback grabbed any unique same-signature program method when the call's exact
 * owner was unloaded — so {@code invokevirtual StringBuilder.toString()} resolved
 * to a program {@code Entry.toString()}, fabricating a self-recursive ITS cycle
 * that left a straight-line method UNKNOWN (residual gap D2). Resolution is now
 * restricted to a declaring class that is a genuine ancestor of the receiver type.
 */
public class CrossClassResolveTest {

    private static Method method(String name, String sig, String declaringClass, String ret) {
        CFG cfg = new CFG();
        cfg.addBlock(new BasicBlock(1, new ArrayList<BytecodeInstruction>()));
        Method m = new Method(name, sig, cfg, TypeEnvironment.empty(), ret);
        m.setDeclaringClass(declaringClass);
        return m;
    }

    /** A library call (external owner) must NOT resolve to a coincidentally
     *  same-signature program method — it is open-world (null), so the ITS emits
     *  an external token, never a spurious self-edge into the unrelated method. */
    @Test
    public void externalCallDoesNotResolveToUnrelatedSameSignatureMethod() {
        Program p = new Program("P");
        p.addMethod(method("toString", "():String", "Entry", "String"));

        assertNull("StringBuilder.toString must stay external, not grab Entry.toString",
                p.resolve(Arrays.asList("java/lang/StringBuilder"), "toString", "():String"));
    }

    /** A method inherited from a loaded supertype still resolves: the exact owner
     *  (the subtype) declares no body, but its ancestor does. */
    @Test
    public void inheritedMethodResolvesToAncestorBody() {
        Program p = new Program("P");
        Method base = method("m", "():void", "Base", "void");
        p.addMethod(base);
        p.addSupertypes("Sub", Arrays.asList("Base"));

        assertSame("Sub.m() resolves to the inherited Base.m()",
                base, p.resolve(Arrays.asList("Sub"), "m", "():void"));
    }

    /** Even with an ancestor present, an unrelated same-signature method of a
     *  sibling class is never the resolution target. */
    @Test
    public void siblingSameSignatureMethodIsNotResolved() {
        Program p = new Program("P");
        p.addMethod(method("m", "():void", "Sibling", "void"));
        p.addSupertypes("Sub", Arrays.asList("Base"));   // Base declares no m()

        assertNull("Sub.m() has no inherited body; Sibling.m() must not be grabbed",
                p.resolve(Arrays.asList("Sub"), "m", "():void"));
    }
}
