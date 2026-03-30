package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertFalse;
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
