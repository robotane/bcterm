package fr.univreunion.bcterm.clp;

import fr.univreunion.bcterm.SharingProgramExample;
import fr.univreunion.bcterm.analysis.pathlength.PathLengthState;
import fr.univreunion.bcterm.jvm.instruction.BytecodeInstruction;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.util.Constants;
import junit.framework.TestCase;

public class ClpPlAnalysisPipelinePathLengthTest extends TestCase {

    public void testPathLengthAttachedToExpandInstructions() {
        Program program = SharingProgramExample.createSharingProgram();
        ClpPlAnalysisPipeline.runPreliminaryAnalyses(program);

        Method expand = program.getMethods().get("expand");
        assertNotNull("expand method must exist", expand);

        boolean foundPathLength = false;
        for (BasicBlock block : expand.getCfg().getBlocks()) {
            for (BytecodeInstruction instruction : block.getInstructions()) {
                Object result = instruction.getAnalysisResult(Constants.ANALYSIS_RESULT_PATH_LENGTH);
                if (result instanceof PathLengthState) {
                    foundPathLength = true;
                    break;
                }
            }
            if (foundPathLength) break;
        }

        assertTrue("At least one instruction in expand must have a PathLengthState result", foundPathLength);
    }
}
