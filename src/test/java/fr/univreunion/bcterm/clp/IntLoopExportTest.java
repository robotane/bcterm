package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.RatiProver;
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
     * Down-counter using real {@code isub} ({@code i = i - step}, step a constant
     * local) TERMINATES. {@code denotSub} models the body as {@code i' = i - step};
     * the step's constant value is recovered by constant-folding the {@code iload
     * step} into {@code iconst 1} ({@code PolyClpRelationBuilder.constantIntLocals} /
     * {@code denot}). The constant is baked into the relation COEFFICIENT
     * ({@code i' = i - 1}, like {@code iinc}), leaving the step argument
     * UNCONSTRAINED — so the real counter measure {@code i} stays rankable.
     *
     * <p>Crucially the step is NOT pinned as a rigid argument equality
     * ({@code LI1 = 1}): that would be unsound (the rigid constant would read as a
     * bounded measure, admitting a spurious ranking of even diverging loops — see
     * {@code increasingIntegerLoopStaysUnknown}). The structural check pins that the
     * folded decrement {@code i' = i - 1} is present and that no {@code LI1 = 1}
     * rigid pin appears in the loop section.
     */
    @Test(timeout = 60000)
    public void subCounterTerminates() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        String clp = ClpPlExporter.export(p);
        File pl = File.createTempFile("bcterm-intloop-sub-", ".pl");
        Files.write(pl.toPath(), clp.getBytes(StandardCharsets.UTF_8));

        int start = clp.indexOf("% Method main_count_sub(");
        int next = clp.indexOf("\n% Method ", start + 10);
        String section = next < 0 ? clp.substring(start) : clp.substring(start, next);
        // Constant folded into the coefficient (i' = i - 1), NOT pinned as a rigid
        // argument equality (LI1 = 1 / LI1 - 1 = 0 must be absent from the loop).
        assertTrue("step must be folded into the decrement (i' = i - 1: -LI3 + LO3 + 1 = 0)",
                section.contains("-LI3 + LO3 + 1 = 0"));
        assertTrue("step must NOT be pinned as a rigid constant argument",
                !section.contains("LI1 - 1 = 0") && !section.contains("LI1 = 1"));

        assertEquals("down-counter using isub (i = i - step) must terminate",
                TerminationResult.TERMINATES,
                new BinTermProver().prove(pl, "m_main_count_sub"));
    }

    /**
     * Geometric down-counter {@code for (i = 100; i > 0; i = i / 2)} is sound but
     * imprecise: it stays UNKNOWN. {@code idiv} truncates toward zero, so the floor
     * bound {@code 2*i' <= i} is UNSOUND for a negative dividend (audit CE 4.1).
     * {@code denotDiv(floorDivision=false)} therefore emits the sign-agnostic
     * truncation envelope {@code i - 1 <= 2*i' <= i + 1} instead. That envelope is
     * sound for both signs but permits the spurious self-step {@code 1 ↦ 1} at
     * {@code i == 1}, so a single affine level mapping cannot rank the loop even
     * though it concretely terminates. Recovering the {@code TERMINATES} verdict would require proving
     * the dividend non-negative at the division (a forward sign pre-pass); until
     * then, soundness is preferred over precision here. {@code main_count_shift}
     * (an arithmetic shift, floor for all signs) is the precise sibling that still
     * TERMINATES.
     */
    @Test(timeout = 60000)
    public void divCounterStaysUnknownSoundly() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        String clp = ClpPlExporter.export(p);
        File pl = File.createTempFile("bcterm-intloop-div-", ".pl");
        Files.write(pl.toPath(), clp.getBytes(StandardCharsets.UTF_8));

        int start = clp.indexOf("% Method main_count_div(");
        int next = clp.indexOf("\n% Method ", start + 10);
        String section = next < 0 ? clp.substring(start) : clp.substring(start, next);
        // The sound truncation envelope must be emitted: i-1 <= 2*i' <= i+1.
        assertTrue("idiv must emit the truncation envelope upper bound (2*i' <= i+1: LI2 - 2*LO2 + 1 >= 0)",
                section.contains("LI2 - 2*LO2 + 1 >= 0"));
        assertTrue("idiv must emit the truncation envelope lower bound (2*i' >= i-1: -LI2 + 2*LO2 + 1 >= 0)",
                section.contains("-LI2 + 2*LO2 + 1 >= 0"));
        // The UNSOUND floor lower bound (2*i' <= i) must NOT be emitted for idiv.
        assertTrue("idiv must NOT emit the unsound floor bound (LI2 - 2*LO2 >= 0)",
                !section.contains("LI2 - 2*LO2 >= 0"));

        assertEquals("geometric idiv loop is sound-but-imprecise (UNKNOWN, not falsely TERMINATES)",
                TerminationResult.UNKNOWN,
                new BinTermProver().prove(pl, "m_main_count_div"));
    }

    /**
     * The same geometric down-counter {@code for (i = 100; i > 0; i = i / 2)}
     * TERMINATES via <b>RaTI</b> on the ITS. The ITS exporter sign-splits the
     * constant-divisor {@code idiv} block on the dividend's sign: the {@code i >= 0}
     * region carries the tight floor envelope {@code i - 1 <= 2*i' <= i} (which the
     * {@code i > 0} guard activates and which strictly decreases {@code i}), the
     * {@code i <= -1} region the sound truncation envelope. The union is exactly
     * {@code idiv} (sound + complete), and only the floor region is feasible under
     * the loop guard, so the halving is now rankable. Counterpart of
     * {@link #divCounterStaysUnknownSoundly} (the affine CLP/cTI path, still UNKNOWN)
     * and the soundness barrier {@link #divNegativeDividendStaysUnknownViaRati}.
     */
    @Test(timeout = 120000)
    public void divCounterTerminatesViaRati() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get("main_count_div");
        File koat = File.createTempFile("bcterm-intloop-divpos-", ".koat");
        Files.write(koat.toPath(), KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        assertEquals("geometric idiv loop i = i/2 under i > 0 terminates once the dividend-sign split applies",
                TerminationResult.TERMINATES,
                new RatiProver().prove(koat));
    }

    /**
     * Soundness guard for {@code idiv}'s rounding (audit CE 4.1): a loop that
     * DIVERGES through a negative dividend must NOT be proved terminating.
     * {@code while (i == -1) i = i / 2 - 1} runs forever ({@code (-1)/2 == 0},
     * {@code 0 - 1 == -1}). The old unsound floor bound {@code 2*i' <= i} forced
     * {@code i' <= -1} at {@code i == -1}, making {@code i' = i/2 - 1 == -2 ≠ -1}
     * so the back-edge looked infeasible — a false TERMINATES. The truncation
     * envelope ({@code denotDiv(floorDivision=false)}) keeps {@code i' = -1}
     * reachable, so the divergence stays visible in the abstraction.
     *
     * <p>This guard runs against <b>RaTI</b>, the sound ranking backend: on the binary
     * loop {@code p(x) :- x = -1, -2 <= y <= -1, p(y)} — where {@code -1 → -1} is a
     * feasible infinite chain — RaTI correctly does not synthesise a ranking, so the
     * verdict stays UNKNOWN. The corrected abstraction keeps that chain visible; the
     * end-to-end soundness of this case rests on the sound backend (RaTI).
     */
    @Test(timeout = 120000)
    public void divNegativeDividendStaysUnknownViaRati() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get("main_div_neg_diverges");
        File koat = File.createTempFile("bcterm-intloop-divneg-", ".koat");
        Files.write(koat.toPath(), KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        assertNotEquals("diverging i = i/2 - 1 loop (negative dividend) must NOT be proved terminating",
                TerminationResult.TERMINATES,
                new RatiProver().prove(koat));
    }

    /**
     * Soundness guard for audit U2 (CE 4.2): {@code while (j > 0) j = (int)(j - (-1e9f));}
     * <em>diverges</em> (the body adds {@code 1e9} each step) and must NOT be proved
     * terminating. The old model abstracted the body to a decrease {@code j' = j - c}
     * by pinning the float literal, treating {@code fsub} as exact integer subtraction
     * and {@code f2i} as the identity. With float literals free, floating-point
     * arithmetic opaque and the {@code f2i} conversion opaque, {@code j'} is left free,
     * so no ranking function exists. Checked against the sound RaTI backend.
     */
    @Test(timeout = 120000)
    public void floatDivergenceStaysUnknownViaRati() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        File f = new File("target/classes/fr/univreunion/bcterm/examples/NumericTerm.class");
        assumeTrue("NumericTerm.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get("divergeViaFloat");
        File koat = File.createTempFile("bcterm-numericterm-fpdiv-", ".koat");
        Files.write(koat.toPath(), KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        assertNotEquals("diverging j = (int)(j - (-1e9f)) loop must NOT be proved terminating",
                TerminationResult.TERMINATES,
                new RatiProver().prove(koat));
    }

    /**
     * Geometric down-counter using a right shift {@code for (i = 100; i > 0; i >>= 1)}
     * TERMINATES. {@code ishr} by 1 is floor-division by 2 ({@code denotDiv} via
     * {@code 2^k}); with the {@code i > 0} guard {@code i} at least halves each step.
     */
    @Test(timeout = 60000)
    public void shiftCounterTerminates() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        File pl = File.createTempFile("bcterm-intloop-shift-", ".pl");
        Files.write(pl.toPath(), ClpPlExporter.export(p).getBytes(StandardCharsets.UTF_8));
        assertEquals("geometric loop i >>= 1 must terminate",
                TerminationResult.TERMINATES,
                new BinTermProver().prove(pl, "m_main_count_shift"));
    }

    /**
     * Stack-balance hardening guard: a method using the opaque binary ops
     * ({@code rem}/{@code and}/{@code or}/{@code xor}/{@code ushr}) must import and
     * export without hanging. Each pops two ints and pushes one; an unmodelled one
     * would leave a stray operand on the abstract stack and could derail the
     * type-analysis fixpoint. The {@code timeout} turns any such regression into a
     * failing test rather than a stuck build.
     */
    @Test(timeout = 60000)
    public void bitwiseOpsExportNoHang() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        String clp = ClpPlExporter.export(p);
        assertTrue("export must produce the bitops method",
                clp.contains("m_main_bitops"));
    }

    /**
     * Soundness guard: an increasing integer loop must stay UNKNOWN. With a
     * negative constant step, {@code i = i - step} is {@code i = i + 1}: {@code i}
     * grows, the {@code i > 0} test never fails, so the loop DIVERGES. It must NOT
     * be proved terminating. This pins that we do not reintroduce the unsound
     * constant-argument injection that presented the rigid constant step as a
     * bounded measure, admitting a spurious ranking of such loops.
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
