package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.BeforeClass;
import org.junit.Test;

import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.TerminationResult;

public class TerminationCasesTest {

    private static File plFile;

    @BeforeClass
    public static void loadAndExport() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/TerminationCases.class");
        assumeTrue("TerminationCases.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        String clp = ClpPlExporter.export(p);
        plFile = File.createTempFile("bcterm-termination-cases-", ".pl");
        Files.write(plFile.toPath(), clp.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void acyclicEntryPointsTerminate() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        String[] methods = {
                "main_term_single",
                "main_term_chain",
                "main_term_walk_from_next",
                "main_term_skip",
                "main_term_append_fresh",
                "main_term_copy_until_null"
        };
        BinTermProver prover = new BinTermProver();
        for (String method : methods) {
            assertEquals(method, TerminationResult.TERMINATES,
                    prover.prove(plFile, "m_" + method));
        }
    }

    @Test
    public void cyclicEntryPointsRemainUnknown() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        String[] methods = {
                "main_unknown_self_cycle",
                "main_unknown_two_cycle",
                "main_unknown_cycle_behind_next",
                "main_unknown_aux_cycle",
                "main_unknown_copy_with_cyclic_source"
        };
        BinTermProver prover = new BinTermProver();
        for (String method : methods) {
            assertEquals(method, TerminationResult.UNKNOWN,
                    prover.prove(plFile, "m_" + method));
        }
    }

    @Test
    public void auxiliaryFieldAcyclicCaseDocumentsCurrentPrecisionGap() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        assertEquals(TerminationResult.UNKNOWN,
                new BinTermProver().prove(plFile, "m_main_term_chase_aux_acyclic"));
    }
}
