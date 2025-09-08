package fr.univreunion.bcterm.solver;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;

import org.junit.BeforeClass;
import org.junit.Test;

import fr.univreunion.bcterm.clp.ClpPlExporter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;

/**
 * Reproduces the article-style termination report (Spoto-Mesnard-Payet
 * TOPLAS 2010, §2) for the Sharing examples of Figure 1 and checks the
 * call-graph extraction that drives the {@code [introduces]}/{@code [inherits]}
 * classification.
 */
public class TerminationReporterTest {

    private static File plFile;
    private static Program program;

    @BeforeClass
    public static void loadAndExport() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/Sharing.class");
        assumeTrue("Sharing.class must exist (run mvn compile first)", f.exists());
        program = ClassFileImporter.fromFile(f);
        String clp = ClpPlExporter.export(program);
        plFile = File.createTempFile("bcterm-report-", ".pl");
        Files.write(plFile.toPath(), clp.getBytes(StandardCharsets.UTF_8));
    }

    // ---- Fast unit tests of the CLP call-graph parser (no cTI) -------------

    @Test
    public void callGraph_extractsBodyPredicatesAndSkipsConstraints() {
        String clp =
                "m_foo(L0) :- b_foo_1(L0).\n" +
                "b_foo_1(L0) :-\n" +
                "    cti:{ L0 >= 0, L0 - L1 - 1 >= 0 },\n" +
                "    b_foo_2(L0, L1).\n" +
                "b_foo_2(L0, L1) :-\n" +
                "    m_bar(L1),\n" +
                "    b_foo_1(L0).\n";          // back-edge: b_foo_2 -> b_foo_1
        Map<String, Set<String>> g = TerminationReporter.callGraph(clp);
        assertEquals(java.util.Collections.singleton("b_foo_1"), g.get("m_foo"));
        assertEquals(java.util.Collections.singleton("b_foo_2"), g.get("b_foo_1"));
        assertTrue("body predicate m_bar found", g.get("b_foo_2").contains("m_bar"));
        assertTrue("back-edge b_foo_1 found", g.get("b_foo_2").contains("b_foo_1"));
        assertFalse("cti constraint atom is not a callee", g.get("b_foo_1").contains("cti"));
    }

    // ---- Article Figure 1 reproductions (require cTI) ---------------------

    @Test
    public void example1_disjointAcyclic_allTerminate() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        String report = TerminationReporter.report(program, plFile, new BinTermProver(), "main_term");
        // Whole program terminates: expand is in the terminating section, and
        // there is no "might not terminate" section.
        assertTrue("expand reported terminating",
                report.contains("Sharing.expand(Sharing):void"));
        assertFalse("no divergence section expected",
                report.contains("might not terminate"));
    }

    @Test
    public void example2_sharingArgument_expandIntroducesMainInherits() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        // sh1.expand(sh1.next): the argument SHARES with the receiver, so the
        // destructive update inside expand keeps extending the iterated list.
        // Non-termination here comes from sharing, not cyclicity — it is caught
        // by the disjointness dimension of the call context.
        String report = TerminationReporter.report(program, plFile, new BinTermProver(), "main_expand_self");
        assertTrue("divergence section present", report.contains("might not terminate"));
        assertTrue("expand introduces non-termination",
                line(report, "Sharing.expand(").contains("[introduces]"));
        assertTrue("main_expand_self inherits non-termination",
                line(report, "main_expand_self").contains("[inherits]"));
    }

    @Test
    public void example3_cyclicArgument_expandIntroducesMainInherits() {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        String report = TerminationReporter.report(program, plFile, new BinTermProver(), "main_cycle");
        assertTrue("divergence section present", report.contains("might not terminate"));
        // expand owns the loop -> introduces; main only calls it -> inherits.
        assertTrue("expand introduces non-termination",
                line(report, "Sharing.expand(").contains("[introduces]"));
        assertTrue("main_cycle inherits non-termination",
                line(report, "main_cycle").contains("[inherits]"));
        // The constructor always terminates.
        assertTrue("<init> still terminates",
                report.contains("Sharing.<init>(Sharing)"));
    }

    /** The report line mentioning {@code needle}. */
    private static String line(String report, String needle) {
        for (String l : report.split("\\R")) if (l.contains(needle)) return l;
        return "";
    }
}
