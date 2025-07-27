package fr.univreunion.bcterm.jvm.loader;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import fr.univreunion.bcterm.analysis.pathlength.PathLengthState;
import fr.univreunion.bcterm.clp.ClpPlAnalysisPipeline;
import fr.univreunion.bcterm.jvm.instruction.AddInstruction;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.CallInstruction;
import fr.univreunion.bcterm.jvm.instruction.DupInstruction;
import fr.univreunion.bcterm.jvm.instruction.GetFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import fr.univreunion.bcterm.jvm.instruction.NewInstruction;
import fr.univreunion.bcterm.jvm.instruction.PutFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.StoreInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.Constants;
import junit.framework.TestCase;

/**
 * Verifies that {@link ClassFileImporter} produces programs structurally
 * equivalent to the hand-built examples in the codebase:
 * SharingProgramExample, LinkedListProgramExample, AliasingCallExample,
 * AliasingSharingCallExample.
 *
 * Each test synthesises the corresponding JVM bytecode using ASM's
 * ClassWriter, imports it, and asserts the expected block structure,
 * instruction types, and CFG edges (including back-edges for loops).
 */
public class ClassFileImporterExamplesTest extends TestCase {

    // =========================================================================
    // SHARING PROGRAM EXAMPLE
    // =========================================================================

    /**
     * expand(Sharing l1):
     *   l2 = this
     *   while (l2 != null) {
     *     l1.next = new Sharing(null)
     *     l1 = l1.next; l2 = l2.next
     *   }
     *
     * Expected CFG (4 blocks):
     *   B0 [load 0, store 2]  → B1
     *   B1 [load 2]           → B2 (ifne, non-null), B3 (ifeq, null exit)
     *   B2 [ifne null, load 1, new, dup, const null, call <init>,
     *       putfield next, load 1, getfield next, store 1,
     *       load 2, getfield next, store 2]  → B1  ← back edge
     *   B3 [ifeq null]        → (no successors)
     */
    public void testSharingExpand() throws IOException {
        Label loop = new Label();
        Label exit = new Label();
        byte[] bytes = buildClass("Sharing",
            def("expand", "(LSharing;)V", mv -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ASTORE, 2);
                mv.visitLabel(loop);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitJumpInsn(Opcodes.IFNULL, exit);
                // non-null body
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitTypeInsn(Opcodes.NEW, "Sharing");
                mv.visitInsn(Opcodes.DUP);
                mv.visitInsn(Opcodes.ACONST_NULL);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "Sharing", "<init>", "(LSharing;)V", false);
                mv.visitFieldInsn(Opcodes.PUTFIELD, "Sharing", "next", "LSharing;");
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitFieldInsn(Opcodes.GETFIELD, "Sharing", "next", "LSharing;");
                mv.visitVarInsn(Opcodes.ASTORE, 1);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitFieldInsn(Opcodes.GETFIELD, "Sharing", "next", "LSharing;");
                mv.visitVarInsn(Opcodes.ASTORE, 2);
                mv.visitJumpInsn(Opcodes.GOTO, loop);
                mv.visitLabel(exit);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
            })
        );

        Program program = ClassFileImporter.fromStream("Sharing", new ByteArrayInputStream(bytes));
        Method expand = program.getMethods().get("expand");

        assertNotNull("expand must be imported", expand);
        assertEquals("(Sharing):void", expand.getSignature());
        assertEquals("expand CFG must have 5 blocks", 5, expand.getCfg().getBlocks().size());

        assertTrue("non-null branch must start with IfNeOfTypeInstruction",
                hasInstructionOfType(expand, IfNeOfTypeInstruction.class));
        assertTrue("null exit must start with IfEqOfTypeInstruction",
                hasInstructionOfType(expand, IfEqOfTypeInstruction.class));
        assertTrue("body must contain CallInstruction (invokespecial <init>)",
                hasInstructionOfType(expand, CallInstruction.class));
        assertTrue("body must contain NewInstruction",
                hasInstructionOfType(expand, NewInstruction.class));
        assertTrue("body must contain DupInstruction",
                hasInstructionOfType(expand, DupInstruction.class));
        assertTrue("body must contain PutFieldInstruction",
                hasInstructionOfType(expand, PutFieldInstruction.class));
        assertTrue("body must contain GetFieldInstruction",
                hasInstructionOfType(expand, GetFieldInstruction.class));
        assertTrue("loop must produce a back edge", hasBackEdge(expand));
    }

    /**
     * <init>(Sharing next):
     *   this.next = next
     *
     * Expected CFG (1 block):
     *   B0 [load 0, load 1, putfield next]
     */
    public void testSharingInit() throws IOException {
        byte[] bytes = buildClass("Sharing",
            def("<init>", "(LSharing;)V", mv -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitFieldInsn(Opcodes.PUTFIELD, "Sharing", "next", "LSharing;");
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
            })
        );

        Program program = ClassFileImporter.fromStream("Sharing", new ByteArrayInputStream(bytes));
        Method init = program.getMethods().get("<init>");

        assertNotNull("<init> must be imported", init);
        assertEquals("(Sharing):void", init.getSignature());
        assertEquals(1, init.getCfg().getBlocks().size());

        List<BytecodeInstruction> instrs = init.getCfg().getBlocks().get(0).getInstructions();
        assertEquals(3, instrs.size());
        assertTrue(instrs.get(0) instanceof LoadInstruction);
        assertTrue(instrs.get(1) instanceof LoadInstruction);
        assertTrue(instrs.get(2) instanceof PutFieldInstruction);
        assertEquals(0, ((LoadInstruction) instrs.get(0)).getIndex());
        assertEquals(1, ((LoadInstruction) instrs.get(1)).getIndex());
    }

    /**
     * End-to-end: import Sharing class (expand + init + simplified main_term),
     * run ClpPlAnalysisPipeline, and verify PathLengthState is attached.
     */
    public void testSharingProgramAnalysisRoundtrip() throws IOException {
        Label loop = new Label();
        Label exit = new Label();
        byte[] bytes = buildClass("Sharing",
            def("expand", "(LSharing;)V", mv -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ASTORE, 2);
                mv.visitLabel(loop);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitJumpInsn(Opcodes.IFNULL, exit);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitTypeInsn(Opcodes.NEW, "Sharing");
                mv.visitInsn(Opcodes.DUP);
                mv.visitInsn(Opcodes.ACONST_NULL);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "Sharing", "<init>", "(LSharing;)V", false);
                mv.visitFieldInsn(Opcodes.PUTFIELD, "Sharing", "next", "LSharing;");
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitFieldInsn(Opcodes.GETFIELD, "Sharing", "next", "LSharing;");
                mv.visitVarInsn(Opcodes.ASTORE, 1);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitFieldInsn(Opcodes.GETFIELD, "Sharing", "next", "LSharing;");
                mv.visitVarInsn(Opcodes.ASTORE, 2);
                mv.visitJumpInsn(Opcodes.GOTO, loop);
                mv.visitLabel(exit);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
            }),
            def("<init>", "(LSharing;)V", mv -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitFieldInsn(Opcodes.PUTFIELD, "Sharing", "next", "LSharing;");
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
            }),
            def("main_term", "([Ljava/lang/String;)V", mv -> {
                // node1 = new Sharing(null)
                mv.visitTypeInsn(Opcodes.NEW, "Sharing");
                mv.visitInsn(Opcodes.DUP);
                mv.visitInsn(Opcodes.ACONST_NULL);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "Sharing", "<init>", "(LSharing;)V", false);
                mv.visitVarInsn(Opcodes.ASTORE, 1);
                // node2 = new Sharing(null)
                mv.visitTypeInsn(Opcodes.NEW, "Sharing");
                mv.visitInsn(Opcodes.DUP);
                mv.visitInsn(Opcodes.ACONST_NULL);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "Sharing", "<init>", "(LSharing;)V", false);
                mv.visitVarInsn(Opcodes.ASTORE, 2);
                // node1.expand(node2)
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "Sharing", "expand", "(LSharing;)V", false);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
            })
        );

        Program program = ClassFileImporter.fromStream("Sharing", new ByteArrayInputStream(bytes));
        assertEquals(3, program.getMethods().size());

        // Run the full analysis pipeline — must not throw
        ClpPlAnalysisPipeline.runPreliminaryAnalyses(program);

        // At least one instruction in expand must have a PathLengthState attached
        Method expand = program.getMethods().get("expand");
        boolean found = false;
        for (BasicBlock bb : expand.getCfg().getBlocks()) {
            for (BytecodeInstruction instr : bb.getInstructions()) {
                if (instr.getAnalysisResult(Constants.ANALYSIS_RESULT_PATH_LENGTH) instanceof PathLengthState) {
                    found = true;
                    break;
                }
            }
        }
        assertTrue("PathLengthState must be attached to expand instructions after pipeline", found);
    }

    // =========================================================================
    // LINKED LIST PROGRAM EXAMPLE
    // =========================================================================

    /**
     * <init>(int value, LinkedList next):
     *   this.value = value; this.next = next
     *
     * Expected CFG (1 block):
     *   B0 [load 0, load 1, putfield value, load 0, load 2, putfield next]
     */
    public void testLinkedListInit() throws IOException {
        byte[] bytes = buildClass("LinkedList",
            def("<init>", "(ILLinkedList;)V", mv -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ILOAD, 1);
                mv.visitFieldInsn(Opcodes.PUTFIELD, "LinkedList", "value", "I");
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitFieldInsn(Opcodes.PUTFIELD, "LinkedList", "next", "LLinkedList;");
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
            })
        );

        Program program = ClassFileImporter.fromStream("LinkedList", new ByteArrayInputStream(bytes));
        Method init = program.getMethods().get("<init>");

        assertNotNull(init);
        assertEquals("(int,LinkedList):void", init.getSignature());
        assertEquals(1, init.getCfg().getBlocks().size());

        List<BytecodeInstruction> instrs = init.getCfg().getBlocks().get(0).getInstructions();
        assertEquals(6, instrs.size());
        assertTrue(instrs.get(2) instanceof PutFieldInstruction);
        assertTrue(instrs.get(5) instanceof PutFieldInstruction);
    }

    /**
     * size():int — recursive:
     *   if (this.next == null) return 1;
     *   else return 1 + this.next.size();
     *
     * Expected CFG (4 blocks):
     *   B0 [load 0, getfield next]              → B1 (ifne, non-null), B3 (ifeq, null)
     *   B1 [ifne null, const 1, load 0, getfield next]  → B2 (call split)
     *   B2 [call size, add]
     *   B3 [ifeq null, const 1]
     */
    public void testLinkedListSize() throws IOException {
        Label nullExit = new Label();
        byte[] bytes = buildClass("LinkedList",
            def("size", "()I", mv -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitFieldInsn(Opcodes.GETFIELD, "LinkedList", "next", "LLinkedList;");
                mv.visitJumpInsn(Opcodes.IFNULL, nullExit);
                // non-null: 1 + this.next.size()
                mv.visitInsn(Opcodes.ICONST_1);
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitFieldInsn(Opcodes.GETFIELD, "LinkedList", "next", "LLinkedList;");
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "LinkedList", "size", "()I", false);
                mv.visitInsn(Opcodes.IADD);
                mv.visitInsn(Opcodes.IRETURN);
                // null: return 1
                mv.visitLabel(nullExit);
                mv.visitInsn(Opcodes.ICONST_1);
                mv.visitInsn(Opcodes.IRETURN);
                mv.visitMaxs(0, 0);
            })
        );

        Program program = ClassFileImporter.fromStream("LinkedList", new ByteArrayInputStream(bytes));
        Method size = program.getMethods().get("size");

        assertNotNull(size);
        assertEquals("():int", size.getSignature());
        assertEquals(4, size.getCfg().getBlocks().size());

        assertTrue("non-null branch must start with IfNeOfTypeInstruction",
                hasInstructionOfType(size, IfNeOfTypeInstruction.class));
        assertTrue("null branch must start with IfEqOfTypeInstruction",
                hasInstructionOfType(size, IfEqOfTypeInstruction.class));
        assertTrue("must have recursive CallInstruction (size)",
                hasInstructionOfType(size, CallInstruction.class));
        assertTrue("must have AddInstruction (1 + next.size())",
                hasInstructionOfType(size, AddInstruction.class));
        assertTrue("must have GetFieldInstruction (this.next)",
                hasInstructionOfType(size, GetFieldInstruction.class));
        assertFalse("size is recursive, not iterative — no back edge",
                hasBackEdge(size));
    }

    /**
     * append(int value):
     *   l2 = this
     *   while (l2.next != null) l2 = l2.next
     *   l2.next = new LinkedList(value, null)
     *
     * Expected CFG (5 blocks):
     *   B0 [load 0, store 2]                             → B1
     *   B1 [load 2, getfield next]                       → B2 (ifne, non-null), B3 (ifeq, null)
     *   B2 [ifne null, load 2, getfield next, store 2]   → B1  ← back edge
     *   B3 [ifeq null, load 2, new, dup, load 1, const null]  → B4 (call split)
     *   B4 [call <init>, putfield next]
     */
    public void testLinkedListAppend() throws IOException {
        Label loop = new Label();
        Label nullNext = new Label();
        byte[] bytes = buildClass("LinkedList",
            def("append", "(I)V", mv -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ASTORE, 2);
                mv.visitLabel(loop);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitFieldInsn(Opcodes.GETFIELD, "LinkedList", "next", "LLinkedList;");
                mv.visitJumpInsn(Opcodes.IFNULL, nullNext);
                // non-null: l2 = l2.next
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitFieldInsn(Opcodes.GETFIELD, "LinkedList", "next", "LLinkedList;");
                mv.visitVarInsn(Opcodes.ASTORE, 2);
                mv.visitJumpInsn(Opcodes.GOTO, loop);
                // null: create and attach new node
                mv.visitLabel(nullNext);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitTypeInsn(Opcodes.NEW, "LinkedList");
                mv.visitInsn(Opcodes.DUP);
                mv.visitVarInsn(Opcodes.ILOAD, 1);
                mv.visitInsn(Opcodes.ACONST_NULL);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "LinkedList", "<init>", "(ILLinkedList;)V", false);
                mv.visitFieldInsn(Opcodes.PUTFIELD, "LinkedList", "next", "LLinkedList;");
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
            })
        );

        Program program = ClassFileImporter.fromStream("LinkedList", new ByteArrayInputStream(bytes));
        Method append = program.getMethods().get("append");

        assertNotNull(append);
        assertEquals("(int):void", append.getSignature());
        assertEquals(5, append.getCfg().getBlocks().size());

        assertTrue("non-null branch must start with IfNeOfTypeInstruction",
                hasInstructionOfType(append, IfNeOfTypeInstruction.class));
        assertTrue("null branch must start with IfEqOfTypeInstruction",
                hasInstructionOfType(append, IfEqOfTypeInstruction.class));
        assertTrue("must have CallInstruction (invokespecial <init>)",
                hasInstructionOfType(append, CallInstruction.class));
        assertTrue("must have PutFieldInstruction (l2.next = new node)",
                hasInstructionOfType(append, PutFieldInstruction.class));
        assertTrue("must have GetFieldInstruction (l2.next)",
                hasInstructionOfType(append, GetFieldInstruction.class));
        assertTrue("loop must produce a back edge", hasBackEdge(append));
    }

    /**
     * getValue() and getNext() — trivial single-block accessors.
     */
    public void testLinkedListAccessors() throws IOException {
        byte[] bytes = buildClass("LinkedList",
            def("getValue", "()I", mv -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitFieldInsn(Opcodes.GETFIELD, "LinkedList", "value", "I");
                mv.visitInsn(Opcodes.IRETURN);
                mv.visitMaxs(0, 0);
            }),
            def("getNext", "()LLinkedList;", mv -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitFieldInsn(Opcodes.GETFIELD, "LinkedList", "next", "LLinkedList;");
                mv.visitInsn(Opcodes.ARETURN);
                mv.visitMaxs(0, 0);
            })
        );

        Program program = ClassFileImporter.fromStream("LinkedList", new ByteArrayInputStream(bytes));

        Method getValue = program.getMethods().get("getValue");
        assertNotNull(getValue);
        assertEquals("():int", getValue.getSignature());
        assertEquals(1, getValue.getCfg().getBlocks().size());
        assertTrue("getValue must load and getfield", hasInstructionOfType(getValue, GetFieldInstruction.class));

        Method getNext = program.getMethods().get("getNext");
        assertNotNull(getNext);
        assertEquals("():LinkedList", getNext.getSignature());
        assertEquals(1, getNext.getCfg().getBlocks().size());
        assertTrue("getNext must load and getfield", hasInstructionOfType(getNext, GetFieldInstruction.class));
    }

    /**
     * main(String[] args) — creates [1, 2, 3] list and gets its size.
     * 3 method calls (init, append×2, size) split this into 5 blocks.
     */
    public void testLinkedListMain() throws IOException {
        byte[] bytes = buildClass("LinkedList",
            def("main", "([Ljava/lang/String;)V", mv -> {
                // new LinkedList(1, null), store l1
                mv.visitTypeInsn(Opcodes.NEW, "LinkedList");
                mv.visitInsn(Opcodes.DUP);
                mv.visitInsn(Opcodes.ICONST_1);
                mv.visitInsn(Opcodes.ACONST_NULL);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "LinkedList", "<init>", "(ILLinkedList;)V", false);
                mv.visitVarInsn(Opcodes.ASTORE, 1);
                // l1.append(2)
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitInsn(Opcodes.ICONST_2);
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "LinkedList", "append", "(I)V", false);
                // l1.append(3)
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitInsn(Opcodes.ICONST_3);
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "LinkedList", "append", "(I)V", false);
                // int size = l1.size(); store l2
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "LinkedList", "size", "()I", false);
                mv.visitVarInsn(Opcodes.ISTORE, 2);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
            })
        );

        Program program = ClassFileImporter.fromStream("LinkedList", new ByteArrayInputStream(bytes));
        Method main = program.getMethods().get("main");

        assertNotNull(main);
        assertEquals("(String[]):void", main.getSignature());
        // 3 method calls (init, append×2, size) → 5 blocks (each call starts a new block)
        assertEquals(5, main.getCfg().getBlocks().size());
        assertTrue("must have CallInstruction (append + size)",
                hasInstructionOfType(main, CallInstruction.class));
        assertTrue("must have NewInstruction", hasInstructionOfType(main, NewInstruction.class));
    }

    // =========================================================================
    // ALIASING CALL EXAMPLE
    // =========================================================================

    /**
     * process(Object p1, Object p2):
     *   [load 0, load 1, load 2]  (3 loads, no side effects)
     *
     * Expected CFG (1 block):
     *   B0 [load 0, load 1, load 2]
     */
    public void testAliasingCallProcess() throws IOException {
        byte[] bytes = buildClass("Object",
            def("process", "(Ljava/lang/Object;Ljava/lang/Object;)V", mv -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
            })
        );

        Program program = ClassFileImporter.fromStream("AliasingCall", new ByteArrayInputStream(bytes));
        Method process = program.getMethods().get("process");

        assertNotNull(process);
        assertEquals("(Object,Object):void", process.getSignature());
        assertEquals(1, process.getCfg().getBlocks().size());

        List<BytecodeInstruction> instrs = process.getCfg().getBlocks().get(0).getInstructions();
        assertEquals("exactly 3 load instructions", 3, instrs.size());
        assertTrue(instrs.get(0) instanceof LoadInstruction);
        assertTrue(instrs.get(1) instanceof LoadInstruction);
        assertTrue(instrs.get(2) instanceof LoadInstruction);
        assertEquals(0, ((LoadInstruction) instrs.get(0)).getIndex());
        assertEquals(1, ((LoadInstruction) instrs.get(1)).getIndex());
        assertEquals(2, ((LoadInstruction) instrs.get(2)).getIndex());
    }

    /**
     * main: creates aliased l1 = l2 = new Object(), then calls process(l1, l2).
     * 1 method call (process) → 2 blocks (call starts a new block).
     *
     * Key: dup + two stores make l1 and l2 alias the same object.
     */
    public void testAliasingCallMain() throws IOException {
        byte[] bytes = buildClass("Object",
            def("main", "([Ljava/lang/String;)V", mv -> {
                // block 1: new Object, dup, store l1, store l2
                mv.visitTypeInsn(Opcodes.NEW, "java/lang/Object");
                mv.visitInsn(Opcodes.DUP);
                mv.visitVarInsn(Opcodes.ASTORE, 1);
                mv.visitVarInsn(Opcodes.ASTORE, 2);
                // block 2: new Object (receiver), load l1, load l2, call process
                mv.visitTypeInsn(Opcodes.NEW, "java/lang/Object");
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "Object", "process",
                        "(Ljava/lang/Object;Ljava/lang/Object;)V", false);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
            })
        );

        Program program = ClassFileImporter.fromStream("AliasingCall", new ByteArrayInputStream(bytes));
        Method main = program.getMethods().get("main");

        assertNotNull(main);
        // 1 method call (process) → 2 blocks (call starts a new block)
        assertEquals(2, main.getCfg().getBlocks().size());
        assertTrue("must have DupInstruction (alias creation)",
                hasInstructionOfType(main, DupInstruction.class));
        assertTrue("must have CallInstruction (process)",
                hasInstructionOfType(main, CallInstruction.class));

        // Count StoreInstructions: 2 (one for l1, one for l2)
        long storeCount = main.getCfg().getBlocks().get(0).getInstructions().stream()
                .filter(i -> i instanceof StoreInstruction).count();
        assertEquals("must have exactly 2 stores (l1 and l2)", 2, storeCount);
    }

    // =========================================================================
    // ALIASING SHARING CALL EXAMPLE
    // =========================================================================

    /**
     * process(Object p1, Object p2):
     *   l3 = p2.next  →  [load 0, load 1, load 2, getfield next, store 3]
     *
     * Expected CFG (1 block).
     */
    public void testAliasingSharingCallProcess() throws IOException {
        byte[] bytes = buildClass("Object",
            def("process", "(Ljava/lang/Object;Ljava/lang/Object;)V", mv -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitFieldInsn(Opcodes.GETFIELD, "Object", "next", "Ljava/lang/Object;");
                mv.visitVarInsn(Opcodes.ASTORE, 3);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
            })
        );

        Program program = ClassFileImporter.fromStream("AliasingSharingCall", new ByteArrayInputStream(bytes));
        Method process = program.getMethods().get("process");

        assertNotNull(process);
        assertEquals("(Object,Object):void", process.getSignature());
        assertEquals(1, process.getCfg().getBlocks().size());

        List<BytecodeInstruction> instrs = process.getCfg().getBlocks().get(0).getInstructions();
        assertEquals(5, instrs.size());
        assertTrue(instrs.get(3) instanceof GetFieldInstruction);
        assertTrue(instrs.get(4) instanceof StoreInstruction);
        assertEquals(3, ((StoreInstruction) instrs.get(4)).getIndex());
    }

    /**
     * main:
     *   l1 = new Object; l2 = new Object; l2.next = l1
     *   new Object.process(l1, l2.next)
     * 1 method call (process) → 2 blocks (call starts a new block).
     */
    public void testAliasingSharingCallMain() throws IOException {
        byte[] bytes = buildClass("Object",
            def("main", "([Ljava/lang/String;)V", mv -> {
                // block 1: new, store l1, new, store l2, l2.next = l1
                mv.visitTypeInsn(Opcodes.NEW, "java/lang/Object");
                mv.visitVarInsn(Opcodes.ASTORE, 1);
                mv.visitTypeInsn(Opcodes.NEW, "java/lang/Object");
                mv.visitVarInsn(Opcodes.ASTORE, 2);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitFieldInsn(Opcodes.PUTFIELD, "Object", "next", "Ljava/lang/Object;");
                // block 2: new Object.process(l1, l2.next)
                mv.visitTypeInsn(Opcodes.NEW, "java/lang/Object");
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitFieldInsn(Opcodes.GETFIELD, "Object", "next", "Ljava/lang/Object;");
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "Object", "process",
                        "(Ljava/lang/Object;Ljava/lang/Object;)V", false);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
            })
        );

        Program program = ClassFileImporter.fromStream("AliasingSharingCall", new ByteArrayInputStream(bytes));
        Method main = program.getMethods().get("main");

        assertNotNull(main);
        assertEquals(2, main.getCfg().getBlocks().size());
        assertTrue("must have PutFieldInstruction (l2.next = l1)",
                hasInstructionOfType(main, PutFieldInstruction.class));
        assertTrue("must have GetFieldInstruction (l2.next as arg)",
                hasInstructionOfType(main, GetFieldInstruction.class));
        assertTrue("must have CallInstruction (process)",
                hasInstructionOfType(main, CallInstruction.class));
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    /** True if any instruction in any block of the method is an instance of type. */
    private static boolean hasInstructionOfType(Method method, Class<?> type) {
        for (BasicBlock bb : method.getCfg().getBlocks()) {
            for (BytecodeInstruction instr : bb.getInstructions()) {
                if (type.isInstance(instr)) return true;
            }
        }
        return false;
    }

    /**
     * True if the CFG contains a back edge: some block at position i has a
     * successor at position j < i in the block list (indicating a loop).
     */
    private static boolean hasBackEdge(Method method) {
        List<BasicBlock> blocks = method.getCfg().getBlocks();
        Map<BasicBlock, Set<BasicBlock>> edges = method.getCfg().getEdges();
        for (int i = 1; i < blocks.size(); i++) {
            Set<BasicBlock> succs = edges.getOrDefault(blocks.get(i), Collections.emptySet());
            for (BasicBlock succ : succs) {
                if (blocks.indexOf(succ) < i) return true;
            }
        }
        return false;
    }

    // --- Class synthesis helpers ---

    @FunctionalInterface
    interface BodyWriter { void write(MethodVisitor mv); }

    static class MethodDef { String name, desc; BodyWriter body; }

    private static MethodDef def(String name, String desc, BodyWriter body) {
        MethodDef m = new MethodDef();
        m.name = name; m.desc = desc; m.body = body;
        return m;
    }

    private static byte[] buildClass(String internalName, MethodDef... methods) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);
        for (MethodDef m : methods) {
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, m.name, m.desc, null, null);
            mv.visitCode();
            m.body.write(mv);
            mv.visitEnd();
        }
        cw.visitEnd();
        return cw.toByteArray();
    }
}
