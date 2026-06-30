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
 * Call-effect (Def 44 "updated") lock-tests on the BST descent across an
 * intermediate comparison call — Kitten's {@code NonEmptyTable.put} shape.
 *
 * <p>Fixture {@link fr.univreunion.bcterm.examples.BstPutAcrossCall}:
 * <ul>
 *   <li>{@code main_put_inline} / {@code main_put} — controls (inline comparison /
 *       LOADED pure {@code Key.compareTo}): the receiver's non-cyclicity survives,
 *       the child getfields stay strict, the descent ranks.</li>
 *   <li>{@code main_put_string} — the comparison is the EXTERNAL
 *       {@code java.lang.String.compareTo}. The NC call rule must reach the
 *       {@code JdkCallEffects} pure-observer whitelist through the
 *       resolution-guarded {@code Summary.mutatedAt} (audit S2/A1): a loaded
 *       homonym must NOT be what keeps this green.</li>
 *   <li>{@code main_put_tangled} — soundness guard: {@code Key.graft(this)} ties
 *       {@code this.left = this} before the descent, which then diverges; no
 *       call-effect refinement may ever prove it terminating.</li>
 * </ul>
 */
public class BstPutAcrossCallTest {

    private static String koatFor(String method) throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/BstPutAcrossCall.class");
        assumeTrue("BstPutAcrossCall.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get(method);
        assumeTrue("entry for " + method + " must exist", entry != null);
        File koat = File.createTempFile("bcterm-bstput-" + method + "-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        return koat.getAbsolutePath();
    }

    @Test(timeout = 120000)
    public void inlineComparisonControlProves() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertEquals("BST descent with an inline int comparison must prove (control)",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("main_put_inline"))));
    }

    @Test(timeout = 120000)
    public void loadedPureCompareToKeepsNc() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertEquals("descent across a LOADED pure compareTo must keep the receiver's NC",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("main_put"))));
    }

    @Test(timeout = 120000)
    public void externalStringCompareToKeepsNc() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertEquals("descent across the EXTERNAL String.compareTo must keep the receiver's NC "
                        + "(JdkCallEffects whitelist via the resolution-guarded mutatedAt)",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("main_put_string"))));
    }

    @Test(timeout = 120000)
    public void mutatingIntermediateCallStaysUnproved() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assertNotEquals("graft cyclifies the tree — the diverging descent must NOT be proved",
                TerminationResult.TERMINATES,
                new RatiProver().prove(new File(koatFor("main_put_tangled"))));
    }
}
