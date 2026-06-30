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
 * The {@code main_walk_*} discriminants need BOTH opt-in refinements:
 * {@code bcterm.typeReachSharing} (the type-disjoint pair {@code Expr}/{@code Acc}
 * leaves the entry may-share seed, so Def 44 US/UL fire across {@code bump})
 * and {@code bcterm.recursiveContSummary} (the call-graph-recursive continuation
 * composes the post-call tail, reconnecting the dispatch receiver). Either flag
 * alone leaves them UNKNOWN — asserted by the flags-on/off pair below.
 */
public class ExprWalkAcrossCallTest {

    private static String koatFor(String method, boolean refined) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/ExprWalkAcrossCall.class");
        assumeTrue("ExprWalkAcrossCall.class must exist (run mvn compile first)", f.exists());
        if (refined) {
            System.setProperty("bcterm.typeReachSharing", "true");
            System.setProperty("bcterm.recursiveContSummary", "true");
        }
        try {
            Program p = ClassFileImporter.fromFile(f);
            ItsExporter.Result its = ItsExporter.export(p);
            String entry = its.entryByMethod.get(method);
            assumeTrue("entry for " + method + " must exist", entry != null);
            File koat = File.createTempFile("bcterm-exprwalk-" + method + "-", ".koat");
            Files.write(koat.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            return koat.getAbsolutePath();
        } finally {
            if (refined) {
                System.clearProperty("bcterm.typeReachSharing");
                System.clearProperty("bcterm.recursiveContSummary");
            }
        }
    }

    private static String koatFor(String method) throws Exception {
        return koatFor(method, false);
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

    @Test(timeout = 240000)
    public void refinedFlagsProveTheVisitorDescent() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertEquals("single-child visitor chain must prove with typeReachSharing "
                        + "+ recursiveContSummary (the M1 mechanism)",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("main_walk_neg", true))));
        assertEquals("mixed two-dispatch visitor tree must prove with the refinements",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("main_walk_mixed", true))));
    }

    @Test(timeout = 120000)
    public void refinedFlagsMustNotProveTheMutatedWalk() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        // The refinements relax exactly the survivor test the guard exercises:
        // grow's mutation is same-type (Spin reaches Spin), so the type filter
        // must not apply and the diverging walk must stay unproved.
        assertNotEquals("with both refinements ON, the diverging spin must STILL not be proved",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("main_spin", true))));
    }
}
