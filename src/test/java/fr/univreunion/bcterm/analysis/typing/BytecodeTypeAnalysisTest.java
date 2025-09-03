package fr.univreunion.bcterm.analysis.typing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis.Result;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis.Ty;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis.TypeFrame;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Tests the per-slot reference/integer type oracle used to gate Def 36 {@code ≥0}.
 */
public class BytecodeTypeAnalysisTest {

    @Test
    public void test_typeOf_primitivesVsReferences() {
        assertEquals(Ty.INT, BytecodeTypeAnalysis.tyOf("int"));
        assertEquals(Ty.INT, BytecodeTypeAnalysis.tyOf("boolean"));
        assertEquals(Ty.REF, BytecodeTypeAnalysis.tyOf("Sharing"));
        assertEquals(Ty.REF, BytecodeTypeAnalysis.tyOf("String[]"));   // arrays are references
        assertEquals(Ty.REF, BytecodeTypeAnalysis.tyOf("java.lang.Object"));
    }

    @Test
    public void test_paramTypes_parsing() {
        assertEquals(0, BytecodeTypeAnalysis.paramTypes("expand():void").size());
        assertEquals(java.util.Arrays.asList("Sharing"),
                BytecodeTypeAnalysis.paramTypes("expand(Sharing):void"));
        assertEquals(java.util.Arrays.asList("int", "Sharing"),
                BytecodeTypeAnalysis.paramTypes("f(int,Sharing):int"));
    }

    @Test
    public void test_expand_entryFrame_referenceParams() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/Sharing.class");
        assertTrue("Sharing.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        Method expand = p.getMethod("expand");

        // expand(Sharing) is virtual: initLocals = this + 1 param = 2, both references.
        Result r = BytecodeTypeAnalysis.analyze(expand, 2);
        TypeFrame entry = r.entry(expand.getStartBlock());
        assertEquals("this is a reference", Ty.REF, entry.local(0));
        assertEquals("param next: Sharing is a reference", Ty.REF, entry.local(1));
        assertEquals("stack empty at entry", 0, entry.stackCount());
    }
}
