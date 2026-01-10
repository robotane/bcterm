package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

import org.junit.BeforeClass;
import org.junit.Test;

import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * ListEx is Figure 2 of Spoto-Mesnard-Payet TOPLAS 2010: the paper proves every
 * recursive method terminates (their termination depends on the acyclic implicit
 * {@code this}, even though {@code main} builds a cyclic {@code l2}).
 *
 * <p>Reproducing this needs the discarded statement-expression results of
 * {@code main} ({@code l1.alternate(l2);} etc.) to be {@code pop}ped: without
 * modelling {@code pop} those values linger on the abstract stack and — because
 * pair-sharing is tracked transitively — spuriously link {@code l1} to the cyclic
 * {@code l2}, so {@code l1} is flagged cyclic and every call is analysed in the
 * conservative cyclic context (all UNKNOWN). With {@code pop} modelled (and the
 * dead value's sharing pruned), {@code l1} stays acyclic, the acyclic-receiver
 * contexts are generated, and the methods are proved.
 *
 * <p>{@code reverse} stays UNKNOWN with the available backends (the paper uses
 * BinTerm, which is unavailable here); see the article-comparison notes.
 */
public class ListExFig2Test {

    private static Map<String, TerminationResult> verdicts;

    @BeforeClass
    public static void exportAndProve() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/ListEx.class");
        assumeTrue("ListEx.class must exist (run mvn compile first)", f.exists());
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        Program p = ClassFileImporter.fromFile(f);
        String clp = ClpPlExporter.export(p);
        File pl = File.createTempFile("bcterm-listex-", ".pl");
        Files.write(pl.toPath(), clp.getBytes(StandardCharsets.UTF_8));
        verdicts = new BinTermProver().proveAll(pl);
    }

    /** Some acyclic-receiver context of {@code m_<method>} is proved terminating. */
    private void assertSomeContextTerminates(String method) {
        boolean ok = false;
        for (Map.Entry<String, TerminationResult> e : verdicts.entrySet()) {
            if (e.getKey().startsWith("m_" + method)
                    && e.getValue() == TerminationResult.TERMINATES) {
                ok = true;
                break;
            }
        }
        assertTrue(method + " must terminate in its acyclic-receiver context"
                + " (Fig 2); verdicts=" + verdicts, ok);
    }

    @Test public void iterTerminates()       { assertSomeContextTerminates("iter"); }
    @Test public void appendTerminates()      { assertSomeContextTerminates("append"); }
    @Test public void alternateTerminates()   { assertSomeContextTerminates("alternate"); }
    @Test public void reverseAccTerminates()  { assertSomeContextTerminates("reverseAcc"); }
}
