package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Audit 1b — a divergent LOCAL lambda invoked through its functional interface. The
 * {@code r.run()} call is, by Class Hierarchy Analysis, an open-world call to the
 * body-less {@code Runnable.run} (a terminating sink), never linked to the analysable
 * {@code lambda$X$N} body — so a closure {@code () -> while(true){}} was proved
 * TERMINATES (a false YES confirmed on RaTI). The fix is an intra-procedural lambda
 * points-to ({@code LambdaLinks}) that pins the receiver closure to its body, plus a
 * sound CHA fallback (every registered {@code run}-closure) for an escaped lambda.
 *
 * <p>Fixtures: {@link fr.univreunion.bcterm.examples.LambdaDiverge} (closure pinned
 * locally), {@link fr.univreunion.bcterm.examples.LambdaEscape} (closure passed to a
 * helper, receiver unknown at the call → fallback), and
 * {@link fr.univreunion.bcterm.examples.LambdaTerm} (a TERMINATING closure that must
 * stay provable — the link must not over-approximate a finite lambda into divergence).
 */
public class LambdaDispatchTest {

    private static String koatFor(String fixture, String method) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/" + fixture + ".class");
        assumeTrue(fixture + ".class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get(method);
        assumeTrue("entry for " + method + " must exist", entry != null);
        File koat = File.createTempFile("bcterm-lambda-" + fixture + "-" + method + "-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        return koat.getAbsolutePath();
    }

    @Test(timeout = 120000)
    public void divergentLocalLambdaStaysUnknownViaRati() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertNotEquals("a method invoking a local closure whose body diverges must NOT be proved terminating",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("LambdaDiverge", "go"))));
    }

    @Test(timeout = 120000)
    public void escapedDivergentLambdaStaysUnknownViaRati() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertNotEquals("a helper invoking a closure parameter must fall back to CHA over all run-closures "
                        + "and so must NOT be proved terminating when one of them diverges",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("LambdaEscape", "invoke"))));
    }

    @Test(timeout = 120000)
    public void terminatingLambdaStaysProvedViaRati() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertEquals("a bounded counter loop calling a TERMINATING closure (x -> x+1) must stay provably "
                        + "terminating — pinning the closure body must not manufacture divergence",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("LambdaTerm", "sumLoop"))));
    }
}
