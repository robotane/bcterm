package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

import org.junit.Test;

import fr.univreunion.bcterm.clp.ItsExporter.NumericEntry;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.ComplexityResult;
import fr.univreunion.bcterm.solver.KoatProver;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Lock-test for the closed-world numeric precondition (Plan A,
 * {@link fr.univreunion.bcterm.examples.NumericPreconditionLoop}).
 *
 * <p>{@code stride} ({@code while(i<n) i+=step}) genuinely diverges for {@code step <= 0}, so
 * it is unprovable open-world. It is only ever called with a positive step, so the convex hull
 * of its call sites ({@code step >= 1}) is a numeric precondition that bounds it.
 * {@link ItsExporter#attachNumericPreconditions} adds a synthetic guarded entry; KoAT with
 * control-flow refinement ({@code --cfr pe}) propagates the guard as a loop invariant and
 * proves a FINITE bound (a sound closed-world termination proof). The soundness witness is its
 * twin {@code strideBad}: same body, but a caller passes {@code step = 0}, so the hull admits a
 * diverging value and KoAT stays {@code inf} (must NOT be discharged). {@code stride}'s
 * open-world entry must also stay {@code inf} — the gain is genuinely closed-world.
 */
public class NumericPreconditionTest {

    private static final String CLASS =
            "target/classes/fr/univreunion/bcterm/examples/NumericPreconditionLoop.class";

    /** KoAT bound for the sub-system from {@code entry}, with CFR (the Plan A closed-world tier). */
    private static ComplexityResult bound(ItsExporter.Result its, String entry) throws Exception {
        File koat = File.createTempFile("bcterm-numpre-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        ComplexityResult c = new KoatProver().analyse(koat, true);
        koat.delete();
        return c;
    }

    @Test(timeout = 120000)
    public void numericPreconditionDischargesClosedWorld() throws Exception {
        assumeTrue("koat2 required", KoatProver.isAvailable());
        File f = new File(CLASS);
        assumeTrue(CLASS + " must exist (run mvn compile first)", f.exists());

        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        Map<String, NumericEntry> num = ItsExporter.attachNumericPreconditions(its);

        NumericEntry pos = num.get("stride");
        assertNotNull("stride must get a numeric closed-world precondition "
                + "(its callers pass only a positive step)", pos);
        assertFalse("the precondition must constrain the inputs", pos.liConstraints.isEmpty());
        assertTrue("stride must get a FINITE bound under its call-site numeric precondition",
                bound(its, pos.functor).isFinite());

        // The open-world (default) entry stays unbounded — the gain is closed-world only.
        assertFalse("stride open-world must stay inf (it diverges for step <= 0)",
                bound(its, its.entryByMethod.get("stride")).isFinite());
    }

    /** The DEFAULT verdict path's numeric tier (no KoAT): RaTI ranks the guarded entry
     *  directly — Apron propagates the call-site hull ({@code step >= 1}) from the synthetic
     *  entry's single in-edge as a reachability invariant into the loop, under which
     *  {@code n - i} decreases strictly. The open-world entry must stay unprovable: the
     *  gain is genuinely closed-world, exactly as with the KoAT bound. */
    @Test(timeout = 120000)
    public void ratiRanksGuardedEntryWithoutKoat() throws Exception {
        assumeTrue("RaTI required", RatiProver.isAvailable());
        File f = new File(CLASS);
        assumeTrue(CLASS + " must exist (run mvn compile first)", f.exists());

        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        Map<String, NumericEntry> num = ItsExporter.attachNumericPreconditions(its);
        RatiProver rati = new RatiProver();

        NumericEntry pos = num.get("stride");
        assertNotNull("stride must get a numeric closed-world precondition", pos);
        assertEquals("RaTI must rank stride from its guarded entry (closed-world, no KoAT)",
                TerminationResult.TERMINATES, rati.prove(its.its, pos.functor, 0));
        assertNotEquals("stride open-world must stay unproved (it diverges for step <= 0)",
                TerminationResult.TERMINATES,
                rati.prove(its.its, its.entryByMethod.get("stride"), 0));

        // Soundness witness: strideBad's hull admits the diverging step = 0, so even the
        // guarded entry must NOT rank.
        NumericEntry neg = num.get("strideBad");
        if (neg != null) {
            assertNotEquals("a hull admitting a diverging actual must not be ranked",
                    TerminationResult.TERMINATES, rati.prove(its.its, neg.functor, 0));
        }
    }

    @Test(timeout = 120000)
    public void divergingActualPreventsDischarge() throws Exception {
        assumeTrue("koat2 required", KoatProver.isAvailable());
        File f = new File(CLASS);
        assumeTrue(CLASS + " must exist (run mvn compile first)", f.exists());

        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        Map<String, NumericEntry> num = ItsExporter.attachNumericPreconditions(its);

        // strideBad: a caller passes step = 0, so the hull admits a diverging value. Even with
        // its guarded entry, KoAT must NOT find a finite bound.
        NumericEntry neg = num.get("strideBad");
        if (neg != null) {
            assertFalse("a precondition that admits a diverging actual must not be bounded",
                    bound(its, neg.functor).isFinite());
        }
        assertFalse("strideBad must stay unbounded open-world",
                bound(its, its.entryByMethod.get("strideBad")).isFinite());
    }
}
