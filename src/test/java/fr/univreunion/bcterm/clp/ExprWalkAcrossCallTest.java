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
 * Call-effect (Def 44 "updated") lock-tests on the visitor descent with a
 * utility call between the {@code getfield} and the recursive dispatch —
 * Kitten's {@code translate} shape in miniature.
 *
 * <p>Fixture {@link fr.univreunion.bcterm.examples.ExprWalkAcrossCall}:
 * <ul>
 *   <li>{@code main_quiet} — control: the same descent WITHOUT the utility call
 *       proves, pinning that the only obstacle elsewhere is the call.</li>
 *   <li>{@code main_spin} — soundness lock for the updated-params survivor test:
 *       {@code Spin.grow(child)} mutates the walked chain through a
 *       {@code putfield} WITHOUT any local {@code store} in the callee body, so a
 *       survivor test keyed on syntactic stores threads {@code child} unchanged
 *       across the call and falsely proves the divergent {@code spin}. It must
 *       never be proved terminating.</li>
 * </ul>
 * The {@code main_walk_*} entries (type-disjoint utility callee) stay UNKNOWN
 * until the type-reachability sharing refinement lands; they are asserted there.
 */
public class ExprWalkAcrossCallTest {

    private static String koatFor(String method) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/ExprWalkAcrossCall.class");
        assumeTrue("ExprWalkAcrossCall.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get(method);
        assumeTrue("entry for " + method + " must exist", entry != null);
        File koat = File.createTempFile("bcterm-exprwalk-" + method + "-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        return koat.getAbsolutePath();
    }

    @Test(timeout = 120000)
    public void quietDescentControlProves() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertEquals("visitor descent without the utility call must prove (control)",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("main_quiet"))));
    }

    @Test(timeout = 120000)
    public void storeFreeHeapMutatorMustHavocTheWalkedChild() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertNotEquals("grow(child) mutates the chain via putfield (no store): the diverging "
                        + "spin must NOT be proved terminating",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("main_spin"))));
    }
}
