package fr.univreunion.bcterm.clp;

import fr.univreunion.bcterm.SharingProgramExample;
import fr.univreunion.bcterm.analysis.AbstractAnalysisEngine;
import fr.univreunion.bcterm.analysis.aliasing.AliasingAnalysisEngine;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityAnalysisEngine;
import fr.univreunion.bcterm.analysis.pathlength.PathLengthAnalysisEngine;
import fr.univreunion.bcterm.analysis.sharing.SharingAnalysisEngine;
import fr.univreunion.bcterm.jvm.state.JVMState;
import fr.univreunion.bcterm.jvm.state.Value;
import fr.univreunion.bcterm.program.Program;
import junit.framework.TestCase;

public class ClpPlExporterTest extends TestCase {

    public void testExportsSharingExpandClauses() {
        Program program = SharingProgramExample.createSharingProgram();
        runPreliminaryAnalyses(program);

        String prolog = ClpPlExporter.toProlog(program);

        assertTrue(prolog.contains("b_expand_1(L0, L1) :-"));
        assertTrue(prolog.contains("b_expand_2(L0, L1, L0)."));
        assertTrue(prolog.contains("b_expand_4(L0, L1, L2, S0) :-"));
        assertTrue(prolog.contains("S0 >= 1"));
        assertTrue(prolog.matches("(?s).*b_expand_5\\(L0, L1, L2, L1, T[0-9]+, T[0-9]+, T[0-9]+\\).*"));
        assertTrue(prolog.matches("(?s).*L2 >= T[0-9]+ \\+ 1.*"));
        assertTrue(prolog.matches("(?s).*b_expand_2\\(L0, T[0-9]+, T[0-9]+\\).*"));
        assertTrue(prolog.matches("(?s).*b_init_1\\(S2, S3\\).*"));
        assertFalse(prolog.contains("b_expand_3(L0, L1, L2, S0) :-"));
    }

    private static void runPreliminaryAnalyses(Program program) {
        execute(program, new AliasingAnalysisEngine());
        execute(program, new SharingAnalysisEngine());
        execute(program, new CyclicityAnalysisEngine());
        execute(program, new PathLengthAnalysisEngine());
    }

    private static void execute(Program program, AbstractAnalysisEngine analysisEngine) {
        JVMState initialState = new JVMState();
        initialState.setLocalVariable(0, Value.NULL);
        program.execute(initialState, analysisEngine);
    }
}
