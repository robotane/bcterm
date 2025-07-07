package fr.univreunion.bcterm.clp;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import fr.univreunion.bcterm.analysis.cyclicity.CyclicVariable;
import fr.univreunion.bcterm.analysis.sharing.SharingPair;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.GetFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import fr.univreunion.bcterm.jvm.instruction.PutFieldInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.Constants;
import junit.framework.TestCase;

public class ClpPlRelationBuilderTest extends TestCase {

    public void testPutFieldRelationUsesOldReceiverValueAndNewReceiverValue() {
        PutFieldInstruction putField = new PutFieldInstruction("next");
        Set<SharingPair> sharing = new HashSet<>();
        sharing.add(new SharingPair("l0", "s0"));
        putField.addAnalysisResult(Constants.ANALYSIS_RESULT_SHARING_PAIRS, sharing);

        CFG cfg = new CFG();
        BasicBlock source = new BasicBlock(1, Arrays.<BytecodeInstruction>asList(
                new LoadInstruction(0),
                new LoadInstruction(1),
                putField));
        BasicBlock target = new BasicBlock(2, java.util.Collections.<BytecodeInstruction>emptyList());
        cfg.addBlock(source);
        cfg.addBlock(target);
        cfg.addEdge(source, target);

        Program program = new Program("PutRelation");
        program.addMethod("put", "(Object):void", cfg);

        String prolog = ClpPlExporter.toProlog(program);

        assertTrue(prolog.contains("b_put_1(L0, L1, O0, O1) :-"));
        assertTrue(prolog.contains("L0 + L1 >= T0"));
        assertTrue(prolog.contains("b_put_2(T0, L1, O0, O1)."));
        assertTrue(prolog.contains("O0 = L0"));
        assertTrue(prolog.contains("O1 = L1"));
        assertFalse(prolog.contains("T0 + L1 >= T0"));
    }

    /**
     * GAP 1: cyclic getfield must generate result >= object (Definition 37 / Example 41:
     * ŝ^{#s-1} ≥ s̃^{#s-1}), not the reversed object >= result.
     */
    public void testCyclicGetFieldConstraintIsResultGeqObject() {
        GetFieldInstruction getField = new GetFieldInstruction("next");
        Set<CyclicVariable> cyclicVars = new HashSet<>();
        cyclicVars.add(new CyclicVariable("s0"));
        getField.addAnalysisResult(Constants.ANALYSIS_RESULT_CYCLIC_VARS, cyclicVars);

        CFG cfg = new CFG();
        BasicBlock source = new BasicBlock(1, Arrays.<BytecodeInstruction>asList(
                new LoadInstruction(0),
                getField));
        BasicBlock target = new BasicBlock(2, Collections.<BytecodeInstruction>emptyList());
        cfg.addBlock(source);
        cfg.addBlock(target);
        cfg.addEdge(source, target);

        Program program = new Program("CyclicGet");
        program.addMethod("get", "(Object):Object", cfg);

        String prolog = ClpPlExporter.toProlog(program);

        // Result (T0) must be >= object (L0): Definition 37 cyclic getfield
        assertTrue("Cyclic getfield must generate T0 >= L0", prolog.contains("T0 >= L0"));
        // Must NOT contain the old reversed direction
        assertFalse("Cyclic getfield must NOT generate L0 >= T0", prolog.contains("L0 >= T0"));
    }

    /**
     * Non-cyclic getfield must generate object >= result + 1 (Definition 37):
     * object path-length strictly exceeds the field path-length.
     */
    public void testNonCyclicGetFieldConstraintIsObjectGeqResultPlusOne() {
        GetFieldInstruction getField = new GetFieldInstruction("next");
        // No cyclicity annotation → non-cyclic path

        CFG cfg = new CFG();
        BasicBlock source = new BasicBlock(1, Arrays.<BytecodeInstruction>asList(
                new LoadInstruction(0),
                getField));
        BasicBlock target = new BasicBlock(2, Collections.<BytecodeInstruction>emptyList());
        cfg.addBlock(source);
        cfg.addBlock(target);
        cfg.addEdge(source, target);

        Program program = new Program("NonCyclicGet");
        program.addMethod("get", "(Object):Object", cfg);

        String prolog = ClpPlExporter.toProlog(program);

        // Object (L0) must be >= result (T0) + 1: Definition 37 non-cyclic getfield
        assertTrue("Non-cyclic getfield must generate L0 >= T0 + 1", prolog.contains("L0 >= T0 + 1"));
    }
}
