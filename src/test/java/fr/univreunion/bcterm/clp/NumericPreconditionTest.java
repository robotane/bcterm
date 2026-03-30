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
 * <p>{@code countdownPos} ({@code while(n!=0)n--}) is unprovable open-world but is only ever
 * called with non-negative constants, so the convex hull of its call sites ({@code 5<=n<=10})
 * is a numeric precondition that bounds it. {@link ItsExporter#attachNumericPreconditions}
 * adds a synthetic guarded entry; KoAT with control-flow refinement ({@code --cfr pe}) then
 * propagates the guard as a loop invariant and proves a FINITE bound — a sound closed-world
 * termination proof. The soundness witness is its twin {@code countdownNeg}: same body, but a
 * caller passes {@code -1}, so the hull admits a diverging value and KoAT stays {@code inf} —
 * it must NOT be discharged. {@code countdownPos}'s open-world entry must also stay
 * {@code inf}: the gain is genuinely closed-world, not an over-claim.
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

        NumericEntry pos = num.get("countdownPos");
        assertNotNull("countdownPos must get a numeric closed-world precondition "
                + "(its callers pass only non-negative constants)", pos);
        assertFalse("the precondition must constrain the input local", pos.liConstraints.isEmpty());
        assertTrue("countdownPos must get a FINITE bound under its call-site numeric precondition",
                bound(its, pos.functor).isFinite());

        // The open-world (default) entry stays unbounded — the gain is closed-world only.
        assertFalse("countdownPos open-world must stay inf (it diverges for n < 0)",
                bound(its, its.entryByMethod.get("countdownPos")).isFinite());
    }

    @Test(timeout = 120000)
    public void divergingActualPreventsDischarge() throws Exception {
        assumeTrue("koat2 required", KoatProver.isAvailable());
        File f = new File(CLASS);
        assumeTrue(CLASS + " must exist (run mvn compile first)", f.exists());

        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        Map<String, NumericEntry> num = ItsExporter.attachNumericPreconditions(its);

        // countdownNeg: a caller passes -1, so the hull includes a diverging value. Even with
        // its guarded entry, KoAT must NOT find a finite bound.
        NumericEntry neg = num.get("countdownNeg");
        if (neg != null) {
            assertFalse("a precondition that admits a diverging actual must not be bounded",
                    bound(its, neg.functor).isFinite());
        }
        assertFalse("countdownNeg must stay unbounded open-world",
                bound(its, its.entryByMethod.get("countdownNeg")).isFinite());
    }
}
