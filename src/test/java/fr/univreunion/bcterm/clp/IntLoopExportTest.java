package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Regression guard: exporting integer-counter loops must TERMINATE. An int loop
 * uses {@code iinc} (now imported) and single-operand compare-to-zero branches
 * (IFLT/IFLE/IFGT/IFGE). When those branches were unsupported their operand was
 * left on the abstract stack; combined with the type analysis's unbounded
 * stack-length join that made the export loop forever (hang). The {@code timeout}
 * turns any such regression into a failing test rather than a stuck build.
 */
public class IntLoopExportTest {

    @Test(timeout = 60000)
    public void intLoopExportTerminates() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        String clp = ClpPlExporter.export(p);
        assertTrue("export must produce the counter-loop methods",
                clp.contains("m_main_count_up") && clp.contains("m_main_count_down"));
    }

    /**
     * Down-counter {@code for (i = n; i > 0; i--)} terminates: the IFGT/IFLE guard
     * carries {@code i > 0} (path-length {@code ≥ 1}) onto the loop edge and
     * {@code iinc -1} decreases it, giving a well-founded measure.
     */
    @Test(timeout = 60000)
    public void downCounterTerminates() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        File pl = File.createTempFile("bcterm-intloop-", ".pl");
        Files.write(pl.toPath(), ClpPlExporter.export(p).getBytes(StandardCharsets.UTF_8));
        assertEquals("down-counter for(i=n;i>0;i--) must terminate",
                TerminationResult.TERMINATES,
                new BinTermProver().prove(pl, "m_main_count_down"));
    }

    /**
     * Up-counter {@code for (i = 0; i < n; i++)} terminates: the IF_ICMP guard
     * carries {@code i ≤ n−1} and {@code iinc +1} increases i. This needs the
     * loop-body block to be INLINED into the loop test so the guard and the
     * increment live in one self-recursive predicate — only then can cTI
     * synthesise the two-variable ranking function {@code n − i}.
     */
    @Test(timeout = 60000)
    public void upCounterTerminates() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        File pl = File.createTempFile("bcterm-intloop-up-", ".pl");
        Files.write(pl.toPath(), ClpPlExporter.export(p).getBytes(StandardCharsets.UTF_8));
        assertEquals("up-counter for(i=0;i<n;i++) must terminate",
                TerminationResult.TERMINATES,
                new BinTermProver().prove(pl, "m_main_count_up"));
    }

    /**
     * {@code isub} is modelled exactly: the loop body {@code i = i - step} emits the
     * difference relation {@code i' = i - step} ({@code denotSub}'s
     * {@code so_{m-2} = si_{m-2} - si_{m-1}}). In the exported loop predicate the
     * locals are step={@code LI1} and i={@code LI3}, so the recursive clause carries
     * {@code LI1 - LI3 + LO3 = 0}.
     *
     * <p>NOTE: this loop is intentionally NOT ranked. cTI would need {@code step ≥ 1}
     * inside the loop predicate, but {@code step}'s constant value is known only at
     * the loop-entry edge and lost once {@code step} becomes a free head argument.
     * Recovering it soundly needs <em>argument specialisation</em> that drops the
     * constant argument entirely: merely pinning it with an in-loop equality
     * ({@code LI1 = c}) is UNSOUND — cTI then latches onto the rigid constant
     * argument as a trivially-bounded measure and wrongly proves even diverging
     * (increasing) integer loops terminating (see
     * {@code increasingIntegerLoopStaysUnknown}). Unlike {@code iinc}, whose
     * decrement constant lives inside the instruction, {@code isub} takes its step
     * from the stack.
     */
    @Test(timeout = 60000)
    public void subModeledAsDifference() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        String clp = ClpPlExporter.export(p);
        int start = clp.indexOf("% Method main_count_sub");
        assertTrue("main_count_sub method must be exported", start >= 0);
        int next = clp.indexOf("\n% Method ", start + 10);
        String section = next < 0 ? clp.substring(start) : clp.substring(start, next);
        assertTrue("isub must emit the difference relation i' = i - step "
                + "(LI1 - LI3 + LO3 = 0)",
                section.contains("LI1 - LI3 + LO3 = 0"));
    }

    /**
     * Soundness guard: an increasing integer loop must stay UNKNOWN. With a
     * negative constant step, {@code i = i - step} is {@code i = i + 1}: {@code i}
     * grows, the {@code i > 0} test never fails, so the loop DIVERGES. It must NOT
     * be proved terminating. This pins that we do not reintroduce the unsound
     * constant-argument injection that made cTI mistake the rigid constant step for
     * a bounded measure and falsely rank such loops.
     */
    @Test(timeout = 60000)
    public void increasingIntegerLoopStaysUnknown() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        File pl = File.createTempFile("bcterm-intloop-subneg-", ".pl");
        Files.write(pl.toPath(), ClpPlExporter.export(p).getBytes(StandardCharsets.UTF_8));
        assertNotEquals("diverging i = i + 1 loop (negative step) must NOT be proved terminating",
                TerminationResult.TERMINATES,
                new BinTermProver().prove(pl, "m_main_count_sub_neg"));
    }
}
