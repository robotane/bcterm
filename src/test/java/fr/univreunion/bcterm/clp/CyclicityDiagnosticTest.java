package fr.univreunion.bcterm.clp;

import fr.univreunion.bcterm.SharingProgramExample;
import fr.univreunion.bcterm.analysis.aliasing.AliasPair;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicVariable;
import fr.univreunion.bcterm.analysis.sharing.SharingPair;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.jvm.instruction.GetFieldInstruction;
import fr.univreunion.bcterm.jvm.instruction.LoadInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.Constants;
import junit.framework.TestCase;

import java.util.List;
import java.util.Set;

/**
 * Diagnostic tests that verify what the cyclicity/aliasing analyses
 * actually attach to the second getfield next in expand block 5.
 * These are the root-cause tests for the T5>=L2 vs L2>=T5+1 issue.
 */
public class CyclicityDiagnosticTest extends TestCase {

    /**
     * The second getfield next in expand block 5 (load 2 → getfield next) pops
     * l2 from the stack. l2 tracks the acyclic cursor through a freshly constructed
     * list, so it must NOT be possibly cyclic at that program point.
     * If it were cyclic, the CLP constraint would be T5 >= L2 (wrong).
     * If non-cyclic, it would be L2 >= T5 + 1 (correct).
     */
    public void testSecondGetFieldNextInExpandIsNonCyclic() {
        Program program = SharingProgramExample.createSharingProgram();
        ClpPlAnalysisPipeline.runPreliminaryAnalyses(program);

        Method expand = findMethod(program, "expand");
        assertNotNull("expand method must exist", expand);

        BasicBlock block5 = findBlock(expand, 4);
        assertNotNull("expand body block (block 4 in .class-loaded CFG) must exist", block5);

        GetFieldInstruction secondGetField = findGetFieldAtIndex(block5, 1);
        assertNotNull("second getfield next must exist in block 5", secondGetField);

        @SuppressWarnings("unchecked")
        Set<CyclicVariable> cyclicVars = (Set<CyclicVariable>)
                secondGetField.getAnalysisResult(Constants.ANALYSIS_RESULT_CYCLIC_VARS);

        // s0 is the analysis name of the stack variable that load 2 pushes (receiver for this getfield).
        // It must NOT be cyclic so we get L2 >= T5 + 1 instead of T5 >= L2.
        boolean s0IsCyclic = cyclicVars != null && cyclicVars.contains(new CyclicVariable("s0"));
        assertFalse("s0 (l2/cursor) must NOT be possibly cyclic at the second getfield next; "
                + "cyclic vars were: " + cyclicVars, s0IsCyclic);
    }

    /**
     * l2 must NOT be a possibly-cyclic variable at the entry of load 2 in block 5
     * (just before the second getfield next). This is the instruction whose attached
     * cyclic set is checked by isPossiblyCyclic.
     */
    public void testL2IsNotCyclicAtLoadBeforeSecondGetField() {
        Program program = SharingProgramExample.createSharingProgram();
        ClpPlAnalysisPipeline.runPreliminaryAnalyses(program);

        Method expand = findMethod(program, "expand");
        BasicBlock block5 = findBlock(expand, 4);

        // The load 2 that feeds the second getfield next is the 6th instruction (index 5)
        // in the body block: call, putfield, load1, getfield, store1, [load2], getfield, store2
        LoadInstruction load2 = findLoadAtIndex(block5, 5);
        assertNotNull("load 2 (before second getfield) must be at index 5 in block 5", load2);
        assertEquals("must be load local 2", 2, load2.getIndex());

        @SuppressWarnings("unchecked")
        Set<CyclicVariable> cyclicVars = (Set<CyclicVariable>)
                load2.getAnalysisResult(Constants.ANALYSIS_RESULT_CYCLIC_VARS);

        boolean l2IsCyclic = cyclicVars != null && cyclicVars.contains(new CyclicVariable("l2"));
        assertFalse("l2 must NOT be possibly cyclic at load 2 before second getfield; "
                + "cyclic vars were: " + cyclicVars, l2IsCyclic);
    }

    /**
     * l1 and l2 must NOT be must-aliases at the entry to load 2 in block 2.
     * The CLP shows L1 = L2 in b_expand_2, which would only appear if the aliasing
     * analysis finds l1 ~ l2 in the must-alias set at that point.
     */
    public void testL1AndL2AreNotMustAliasedAtBlock2Entry() {
        Program program = SharingProgramExample.createSharingProgram();
        ClpPlAnalysisPipeline.runPreliminaryAnalyses(program);

        Method expand = findMethod(program, "expand");
        BasicBlock block2 = findBlock(expand, 2);

        // load 2 is the only instruction in block 2
        LoadInstruction load2 = findLoadAtIndex(block2, 0);
        assertNotNull("load 2 must be the first instruction in block 2", load2);

        @SuppressWarnings("unchecked")
        Set<AliasPair> aliasPairs = (Set<AliasPair>)
                load2.getAnalysisResult(Constants.ANALYSIS_RESULT_ALIAS_PAIRS);

        boolean l1AliasL2 = aliasPairs != null
                && (aliasPairs.contains(new AliasPair("l1", "l2"))
                        || aliasPairs.contains(new AliasPair("l2", "l1")));
        assertFalse("l1 and l2 must NOT be must-aliases at block 2 entry; "
                + "alias pairs were: " + aliasPairs, l1AliasL2);
    }

    /**
     * The CLP produced must contain L2 >= T[n] + 1 (non-cyclic constraint for
     * the second getfield next on l2) and must NOT contain T[n] >= L2 (cyclic).
     */
    public void testExpandCLPHasNonCyclicGetFieldConstraintForL2() {
        Program program = SharingProgramExample.createSharingProgram();
        ClpPlAnalysisPipeline.runPreliminaryAnalyses(program);

        String prolog = ClpPlExporter.toProlog(program);

        // Find the fallthrough clause for block 5 (after the <init> call)
        String[] lines = prolog.split("\n");
        StringBuilder fallthroughClause = new StringBuilder();
        boolean inFallthrough = false;
        for (String line : lines) {
            if (line.startsWith("b_expand_4_k1_2_fallthrough")) inFallthrough = true;
            if (inFallthrough) {
                fallthroughClause.append(line).append("\n");
                if (line.contains("b_expand_2(")) break;
            }
        }

        String clause = fallthroughClause.toString();
        assertFalse("clause must not be empty", clause.isEmpty());

        // The second getfield next constraint must be L2 >= T[n] + 1
        assertTrue("b_expand_4_k1_2_fallthrough must contain L2 >= T[n] + 1 for the non-cyclic l2 getfield; "
                + "clause was:\n" + clause,
                clause.matches("(?s).*L2 >= T[0-9]+ \\+ 1.*"));

        // The cyclic (wrong) direction must NOT appear for this getfield
        // (T[n] >= L2 would be generated only if l2 is marked possibly cyclic)
        assertFalse("b_expand_4_k1_2_fallthrough must NOT contain T[n] >= L2; "
                + "clause was:\n" + clause,
                clause.matches("(?s).*T[0-9]+ >= L2[,} ].*"));
    }

    // --- helpers ---

    private static Method findMethod(Program program, String name) {
        for (Method m : program.getMethods().values()) {
            if (m.getName().equals(name)) return m;
        }
        return null;
    }

    private static BasicBlock findBlock(Method method, int id) {
        for (BasicBlock block : method.getCfg().getBlocks()) {
            if (block.getId() == id) return block;
        }
        return null;
    }

    private static GetFieldInstruction findGetFieldAtIndex(BasicBlock block, int nthGetField) {
        List<BytecodeInstruction> instrs = block.getInstructions();
        int count = 0;
        for (BytecodeInstruction instr : instrs) {
            if (instr instanceof GetFieldInstruction) {
                if (count == nthGetField) return (GetFieldInstruction) instr;
                count++;
            }
        }
        return null;
    }

    private static LoadInstruction findLoadAtIndex(BasicBlock block, int instrIndex) {
        List<BytecodeInstruction> instrs = block.getInstructions();
        if (instrIndex >= instrs.size()) return null;
        BytecodeInstruction instr = instrs.get(instrIndex);
        return (instr instanceof LoadInstruction) ? (LoadInstruction) instr : null;
    }
}
