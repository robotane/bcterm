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

/**
 * Return-value threading: a method that calls a value-returning method and then
 * traverses the result terminates, because the result's path length is threaded
 * (RET output) and bound to the returned value at the callee's exit blocks.
 */
public class ReturnValueCasesTest {

    private static File plFile;

    @BeforeClass
    public static void loadAndExport() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/ReturnValueCases.class");
        assumeTrue("ReturnValueCases.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        String clp = ClpPlExporter.export(p);
        plFile = File.createTempFile("bcterm-returnvalue-", ".pl");
        Files.write(plFile.toPath(), clp.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void traversingANonRecursiveReturnTerminates() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        BinTermProver prover = new BinTermProver();
        // useGetTail calls getTail() (a value-returning method) and walks its
        // result; the threaded RET bound (len(result) <= len(this) - 1) makes it
        // rankable.
        assertEquals("main_use_get_tail", TerminationResult.TERMINATES,
                prover.prove(plFile, "m_main_use_get_tail"));
        assertEquals("main_last_tail", TerminationResult.TERMINATES,
                prover.prove(plFile, "m_main_last_tail"));
    }
}
