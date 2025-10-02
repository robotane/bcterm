package fr.univreunion.bcterm.solver;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;

/**
 * KoAT2 complexity backend — parses KoAT's {@code <bound> {O(...)}} output and,
 * end to end, infers a worst-case runtime bound from the path-length ITS. The
 * headline case is the doubly-nested counted loop {@code NumericLoops.nested},
 * which yields a quadratic bound — a result neither cTI nor iRankFinder produces
 * (they decide termination, not complexity).
 */
public class KoatProverTest {

    // ---- output parsing (no binary needed) ----

    @Test
    public void parsesPolynomialBound() {
        ComplexityResult r = KoatProver.parse("Computed bound\n2*Arg_0*Arg_1+5*Arg_0+3 {O(n^2)}\n");
        assertTrue(r.isFinite());
        assertEquals("2*Arg_0*Arg_1+5*Arg_0+3", r.bound());
        assertEquals("O(n^2)", r.bigO());
    }

    @Test
    public void parsesLinearBound() {
        ComplexityResult r = KoatProver.parse("Arg_0+1 {O(n)}");
        assertTrue(r.isFinite());
        assertEquals("O(n)", r.bigO());
    }

    @Test
    public void parsesInfinity() {
        ComplexityResult r = KoatProver.parse("inf {Infinity}");
        assertFalse(r.isFinite());
        assertEquals(ComplexityResult.INFINITE, r);
    }

    // ---- end to end ----

    @Test(timeout = 120000)
    public void nestedLoopIsQuadratic() throws Exception {
        assumeTrue("koat2 required", KoatProver.isAvailable());
        File cls = new File("target/classes/fr/univreunion/bcterm/examples/NumericLoops.class");
        assumeTrue("NumericLoops.class must exist", cls.exists());

        Program p = ClassFileImporter.fromFile(cls);
        ItsExporter.Result its = ItsExporter.export(p);
        File koat = File.createTempFile("bcterm-nested-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, its.entryByMethod.get("nested")).getBytes(StandardCharsets.UTF_8));

        ComplexityResult c = new KoatProver().analyse(koat);
        assertTrue("nested counted loops must have a finite bound", c.isFinite());
        assertEquals("doubly-nested counted loop is quadratic", "O(n^2)", c.bigO());
    }
}
