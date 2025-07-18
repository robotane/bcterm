package fr.univreunion.bcterm.jvm.loader;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import fr.univreunion.bcterm.jvm.instruction.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import junit.framework.TestCase;

/**
 * Tests for {@link ClassFileImporter}.
 *
 * Each test synthesises a minimal .class file using ASM's ClassWriter so no
 * compiled fixture files are needed.
 */
public class ClassFileImporterTest extends TestCase {

    // -----------------------------------------------------------------------
    // buildSignature / simpleClassName helpers
    // -----------------------------------------------------------------------

    public void testBuildSignatureVoid() {
        assertEquals("():void", ClassFileImporter.buildSignature("()V"));
    }

    public void testBuildSignatureOneParam() {
        assertEquals("(Object):void",
                ClassFileImporter.buildSignature("(Ljava/lang/Object;)V"));
    }

    public void testBuildSignatureMultipleParams() {
        assertEquals("(int,Object):boolean",
                ClassFileImporter.buildSignature("(ILjava/lang/Object;)Z"));
    }

    public void testSimpleClassName() {
        assertEquals("Sharing", ClassFileImporter.simpleClassName("fr/univreunion/Sharing"));
        assertEquals("Foo", ClassFileImporter.simpleClassName("Foo"));
    }

    // -----------------------------------------------------------------------
    // Import: simple method with no branches
    // -----------------------------------------------------------------------

    public void testImportLoadStoreMethod() throws IOException {
        // Bytecode: aload 1, astore 2, return
        byte[] bytes = classWithMethod("copy", "(Ljava/lang/Object;)V", mv -> {
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitVarInsn(Opcodes.ASTORE, 2);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(1, 3);
        });

        Program program = ClassFileImporter.fromStream("TestClass",
                new ByteArrayInputStream(bytes));

        Method copy = program.getMethods().get("copy");
        assertNotNull("copy method must be imported", copy);

        List<BasicBlock> blocks = copy.getCfg().getBlocks();
        assertFalse("CFG must have at least one block", blocks.isEmpty());

        // First (and only) block should contain Load then Store
        List<BytecodeInstruction> instrs = blocks.get(0).getInstructions();
        assertEquals(2, instrs.size());
        assertTrue(instrs.get(0) instanceof LoadInstruction);
        assertTrue(instrs.get(1) instanceof StoreInstruction);
        assertEquals(1, ((LoadInstruction)  instrs.get(0)).getIndex());
        assertEquals(2, ((StoreInstruction) instrs.get(1)).getIndex());
    }

    // -----------------------------------------------------------------------
    // Import: ifnull branch → two successor blocks with ifeq / ifne prefix
    // -----------------------------------------------------------------------

    public void testImportIfNullProducesConditionPrefixes() throws IOException {
        // Bytecode:
        //   aload 0
        //   ifnull nullLabel    ← if null: jump to nullLabel
        //   aload 0             ← non-null path
        //   astore 1
        //   return
        // nullLabel:
        //   return
        Label nullLabel = new Label();
        byte[] bytes = classWithMethod("check", "(Ljava/lang/Object;)V", mv -> {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitJumpInsn(Opcodes.IFNULL, nullLabel);
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.ASTORE, 1);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitLabel(nullLabel);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(1, 2);
        });

        Program program = ClassFileImporter.fromStream("TestClass",
                new ByteArrayInputStream(bytes));

        Method check = program.getMethods().get("check");
        assertNotNull("check method must be imported", check);

        List<BasicBlock> blocks = check.getCfg().getBlocks();
        // Expected blocks:
        //   Block 0 : [load 0]          — the block that ends before IFNULL
        //   Block 1 : [ifne null, ...]   — fall-through (non-null path)
        //   Block 2 : [ifeq null]        — jump-target (null path)
        assertTrue("At least 3 blocks expected for ifnull pattern", blocks.size() >= 3);

        // Find the block that starts with IfNeOfTypeInstruction (non-null branch)
        boolean foundIfne = false;
        boolean foundIfeq = false;
        for (BasicBlock bb : blocks) {
            if (bb.getInstructions().isEmpty()) continue;
            BytecodeInstruction first = bb.getInstructions().get(0);
            if (first instanceof IfNeOfTypeInstruction) foundIfne = true;
            if (first instanceof IfEqOfTypeInstruction) foundIfeq = true;
        }
        assertTrue("Non-null branch block must start with IfNeOfTypeInstruction", foundIfne);
        assertTrue("Null branch block must start with IfEqOfTypeInstruction",     foundIfeq);
    }

    // -----------------------------------------------------------------------
    // Import: ifnonnull branch
    // -----------------------------------------------------------------------

    public void testImportIfNonNullProducesConditionPrefixes() throws IOException {
        // aload 0; ifnonnull nonNullLabel; return; nonNullLabel: astore 1; return
        Label nonNullLabel = new Label();
        byte[] bytes = classWithMethod("check2", "(Ljava/lang/Object;)V", mv -> {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitJumpInsn(Opcodes.IFNONNULL, nonNullLabel);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitLabel(nonNullLabel);
            mv.visitVarInsn(Opcodes.ASTORE, 1);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(1, 2);
        });

        Program program = ClassFileImporter.fromStream("TestClass2",
                new ByteArrayInputStream(bytes));

        Method check2 = program.getMethods().get("check2");
        assertNotNull(check2);

        boolean foundIfne = false, foundIfeq = false;
        for (BasicBlock bb : check2.getCfg().getBlocks()) {
            if (bb.getInstructions().isEmpty()) continue;
            BytecodeInstruction first = bb.getInstructions().get(0);
            if (first instanceof IfNeOfTypeInstruction) foundIfne = true;
            if (first instanceof IfEqOfTypeInstruction) foundIfeq = true;
        }
        assertTrue("ifnonnull jump-target must start with IfNeOfTypeInstruction", foundIfne);
        assertTrue("ifnonnull fall-through must start with IfEqOfTypeInstruction", foundIfeq);
    }

    // -----------------------------------------------------------------------
    // Import: method signature mapping
    // -----------------------------------------------------------------------

    public void testMethodSignatureIsMapped() throws IOException {
        // void expand(Foo receiver) — aload 0, astore 1, return
        byte[] bytes = classWithMethod("expand", "(LFoo;)V", mv -> {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.ASTORE, 1);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(1, 2);
        });

        Program program = ClassFileImporter.fromStream("Foo",
                new ByteArrayInputStream(bytes));

        Method expand = program.getMethods().get("expand");
        assertNotNull("expand method must be imported", expand);
        assertEquals("(Foo):void", expand.getSignature());
    }

    // -----------------------------------------------------------------------
    // Round-trip sanity: the Sharing.expand CFG structure
    //
    // Replicates the CFG from SharingProgramExample programmatically as real
    // JVM bytecode, then imports it and verifies the block count and conditions.
    // -----------------------------------------------------------------------

    public void testExpandLikePattern() throws IOException {
        // Mirrors the expand() method of the Sharing example:
        //   block1: aload 0, astore 2
        //   loop:
        //     aload 2
        //     ifnull exit        ← null branch (exit loop)
        //     aload 1
        //     astore 3
        //     goto loop
        //   exit:
        //     return
        Label loop = new Label();
        Label exit = new Label();
        byte[] bytes = classWithMethod("expand", "(LSharing;LSharing;)V", mv -> {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.ASTORE, 2);
            mv.visitLabel(loop);
            mv.visitVarInsn(Opcodes.ALOAD, 2);
            mv.visitJumpInsn(Opcodes.IFNULL, exit);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitVarInsn(Opcodes.ASTORE, 3);
            mv.visitJumpInsn(Opcodes.GOTO, loop);
            mv.visitLabel(exit);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(1, 4);
        });

        Program program = ClassFileImporter.fromStream("Sharing",
                new ByteArrayInputStream(bytes));

        Method expand = program.getMethods().get("expand");
        assertNotNull("expand method must be imported", expand);

        // Must have at least 3 blocks: pre-loop, non-null body, null exit
        assertTrue("expand CFG must have ≥ 3 blocks", expand.getCfg().getBlocks().size() >= 3);

        // Must have at least one ifeq (null exit) and one ifne (non-null body) block
        boolean hasIfeq = false, hasIfne = false;
        for (BasicBlock bb : expand.getCfg().getBlocks()) {
            if (bb.getInstructions().isEmpty()) continue;
            BytecodeInstruction first = bb.getInstructions().get(0);
            if (first instanceof IfEqOfTypeInstruction) hasIfeq = true;
            if (first instanceof IfNeOfTypeInstruction) hasIfne = true;
        }
        assertTrue("Null-exit block must start with IfEqOfTypeInstruction",    hasIfeq);
        assertTrue("Non-null body block must start with IfNeOfTypeInstruction", hasIfne);
    }

    // -----------------------------------------------------------------------
    // Helper: synthesise a minimal .class file with one method
    // -----------------------------------------------------------------------

    @FunctionalInterface
    interface MethodBodyWriter {
        void write(MethodVisitor mv);
    }

    private static byte[] classWithMethod(String methodName, String desc, MethodBodyWriter body) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "TestClass", null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, methodName, desc, null, null);
        mv.visitCode();
        body.write(mv);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }
}
