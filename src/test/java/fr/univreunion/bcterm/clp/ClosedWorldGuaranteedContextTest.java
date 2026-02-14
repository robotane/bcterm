package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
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
 * Lock-test for the closed-world <em>guaranteed-context</em> discharge (residual gap
 * A1, {@code Sharing.iter}).
 *
 * <pre>{@code  void iter(Sharing arg1) {
 *      Sharing cursor = this;
 *      while (cursor != null) {
 *          arg1.next = new Sharing(null);
 *          arg1 = arg1.next;
 *          cursor = cursor.next;        // walks this.next* — terminates iff `this` acyclic
 *      }
 *  } }</pre>
 *
 * {@code iter} terminates only for an <em>acyclic</em> receiver, so its worst-case
 * (default) context is honestly UNKNOWN and its speculative all-acyclic context proves
 * only CONDITIONALLY ("acyclic inputs"). But {@code Sharing.main} — the program's sole
 * caller of {@code iter} — passes a freshly built acyclic chain as the receiver (the one
 * cyclic structure it builds, {@code o2.next… = o2}, is passed as {@code arg1}, not the
 * receiver). In a whole-program (closed-world) analysis {@code iter} is therefore only
 * ever entered with an acyclic receiver, so the meet of its call-site contexts
 * ({@code nc={this}, this ⊥ arg1}) is a precondition holding on every actual entry —
 * proving termination under it is an UNCONDITIONAL whole-program proof.
 *
 * <p>{@link ItsExporter} exports that guaranteed-context sub-system as a separate start
 * functor ({@link ItsExporter.Result#guaranteedEntryByMethod}); RaTI ranks it on the
 * strict {@code cursor = cursor.next} decrease the default context havocs across the
 * {@code new Sharing(null)} call. This pins:
 * <ul>
 *   <li>{@code iter} HAS a guaranteed entry and RaTI proves it (unconditional);</li>
 *   <li>{@code iter}'s DEFAULT entry stays unprovable — the gain is closed-world, not an
 *       over-claim of the worst case;</li>
 *   <li>barrier: {@code CyclicalListDuplicate.duplicate} (a genuinely cyclic traversal)
 *       gets NO guaranteed entry — its caller passes a cyclic structure, so the meet is
 *       DEFAULT and it stays UNKNOWN. Over-discharging it would be UNSOUND.</li>
 * </ul>
 */
public class ClosedWorldGuaranteedContextTest {

    private static ItsExporter.Result export(String jarPath) throws Exception {
        Program p = ClassFileImporter.fromFile(new File(jarPath));   // whole-program (jar) load
        return ItsExporter.export(p);
    }

    private static TerminationResult prove(ItsExporter.Result its, String entry) throws Exception {
        File koat = File.createTempFile("bcterm-cwg-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        TerminationResult r = new RatiProver().prove(koat);
        koat.delete();
        return r;
    }

    @Test(timeout = 120000)
    public void sharingIterProvenUnconditionallyViaGuaranteedContext() throws Exception {
        String jar = "benchmarks/tpdb_julia09/Sharing.jar";
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assumeTrue(jar + " must exist", new File(jar).exists());

        ItsExporter.Result its = export(jar);
        String guaranteed = its.guaranteedEntryByMethod.get("iter");
        assertNotNull("iter must get a closed-world guaranteed context (its sole caller "
                + "main passes an acyclic receiver)", guaranteed);

        // The guaranteed context ranks the cursor walk: UNCONDITIONAL whole-program proof.
        assertEquals("iter must prove TERMINATES on its guaranteed-context functor",
                TerminationResult.TERMINATES, prove(its, guaranteed));

        // The default (worst-case, possibly-cyclic receiver) context stays unprovable —
        // confirming the discharge is closed-world, not an over-claim of the worst case.
        String dflt = its.entryByMethod.get("iter");
        assertNotNull(dflt);
        assertNotEquals("the guaranteed functor must differ from the default one", dflt, guaranteed);
        assertNotEquals("iter's default (possibly-cyclic) context must NOT prove — iter does "
                        + "not terminate for a cyclic receiver",
                TerminationResult.TERMINATES, prove(its, dflt));
    }

    @Test(timeout = 120000)
    public void cyclicTraversalGetsNoGuaranteedDischarge() throws Exception {
        String jar = "benchmarks/tpdb_julia09/CyclicalListDuplicate.jar";
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assumeTrue(jar + " must exist", new File(jar).exists());

        ItsExporter.Result its = export(jar);
        // duplicate() walks a list its caller built cyclic — the meet over its call sites
        // cannot mark the receiver acyclic, so no guaranteed context is exported and it
        // stays UNKNOWN. Discharging it would be an unsound proof of a non-terminating loop.
        assertNull("a genuinely cyclic traversal must get NO guaranteed-context discharge",
                its.guaranteedEntryByMethod.get("duplicate"));
        assertNotEquals("duplicate must stay UNKNOWN on its default context",
                TerminationResult.TERMINATES, prove(its, its.entryByMethod.get("duplicate")));
    }
}
