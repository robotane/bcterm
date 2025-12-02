package fr.univreunion.bcterm.solver;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.BeforeClass;
import org.junit.Test;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;

/**
 * The prover-layer soundness gate {@link NegativeRecursionGuard}: a cTI-only
 * TERMINATES is trusted only when the method's recursion stays in cTI's sound
 * (non-negative) domain. cTI is unsound on a recursive relation whose progress
 * variable can be negative (it assumes a non-negative level mapping); BCTerm's
 * by-value integers (Def 24) can be negative, escaping that envelope.
 *
 * <p>{@code main_div_neg_diverges} ({@code while (i == -1) i = i/2 - 1;}) pins the
 * recursion variable to {@code -1} and diverges — the guard must flag it so the
 * portfolio declines cTI's spurious "terminates" there (closing CE 4.1). A method
 * with no recursion ({@code <init>}) must not be flagged.
 */
public class NegativeRecursionGuardTest {

    private static ItsExporter.Result its;

    @BeforeClass
    public static void export() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/IntLoop.class");
        assumeTrue("IntLoop.class must exist (run mvn compile first)", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        its = ItsExporter.export(p);
    }

    @Test
    public void negativePinnedRecursionIsFlagged() {
        String entry = its.entryByMethod.get("main_div_neg_diverges");
        assertTrue("a recursion pinning the variable to -1 must be flagged negative-capable "
                + "(so a cTI-only TERMINATES is declined)",
                NegativeRecursionGuard.mayRecurseNegative(its.its, entry));
    }

    @Test
    public void nonRecursiveMethodIsNotFlagged() {
        String entry = its.entryByMethod.get("<init>");
        assertFalse("a method with no cyclic transition has no negative recursion",
                NegativeRecursionGuard.mayRecurseNegative(its.its, entry));
    }

    @Test
    public void nullEntryIsConservativelyFlagged() {
        assertTrue("an unknown entry (no ITS body) is treated conservatively as negative-capable",
                NegativeRecursionGuard.mayRecurseNegative(its.its, null));
    }
}
