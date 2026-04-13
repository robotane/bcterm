package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Audit U5 — category-2 JVM local-slot renumbering at the call boundary. A
 * {@code long}/{@code double} parameter occupies two JVM local slots, so a
 * reference parameter declared after it lives at a shifted slot. The divergent-call
 * transition (Def 53 clause 6) must route each actual to the callee's real slot, not
 * positionally to local {@code k}; otherwise a reference argument is bound to the
 * dead cat-2 high-half slot and the callee's real local is reset to 0, hiding the
 * callee's divergence (a false TERMINATES).
 *
 * <p>Fixture {@link fr.univreunion.bcterm.examples.SlotCat2}: static
 * {@code spin(long pad, Node n)} recurses on the same {@code n} forever — it
 * diverges and must NOT be proved terminating.
 */
public class Cat2SlotTest {

    /** A cat-2 parameter shifts every later parameter's slot (the core of U5). */
    @Test
    public void category2ParameterShiftsLaterSlots() {
        // static spin(long pad, Node n): pad at slots 0-1, n at slot 2.
        CallInstruction staticCall =
                new CallInstruction("SlotCat2.spin(long,Node):void", true, false);
        assertArrayEquals("static (long, Node): n must land at slot 2",
                new int[] {0, 2}, staticCall.calleeArgSlots());

        // instance m(long x, Node b): this=0, x at 1-2, b at slot 3.
        CallInstruction instanceCall =
                new CallInstruction("C.m(long,Node):void", false, true);
        assertArrayEquals("instance (long, Node): receiver 0, b at slot 3",
                new int[] {0, 1, 3}, instanceCall.calleeArgSlots());

        // a double behaves like a long; an int and a reference stay one slot each.
        CallInstruction mixed =
                new CallInstruction("C.f(int,double,Node):void", true, false);
        assertArrayEquals("static (int, double, Node): int 0, double 1-2, Node 3",
                new int[] {0, 1, 3}, mixed.calleeArgSlots());

        // arrays of long/double are references — one slot, no shift.
        CallInstruction arrays =
                new CallInstruction("C.g(long[],Node):void", true, false);
        assertArrayEquals("static (long[], Node): both one slot",
                new int[] {0, 1}, arrays.calleeArgSlots());
    }

    /**
     * End-to-end soundness guard: the diverging static {@code spin(long, Node)} must
     * NOT be proved terminating. With the positional binding the recursion variable
     * {@code n} (slot 2) was reset to {@code 0} at every callee entry, so the
     * {@code n != null} guard read {@code 0} and the recursion looked finite.
     */
    @Test(timeout = 120000)
    public void divergingCat2RecursionStaysUnknownViaRati() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        File f = new File("target/classes/fr/univreunion/bcterm/examples/SlotCat2.class");
        assumeTrue("SlotCat2.class must exist", f.exists());
        Program p = ClassFileImporter.fromFile(f);
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = its.entryByMethod.get("spin");
        File koat = File.createTempFile("bcterm-slotcat2-spin-", ".koat");
        Files.write(koat.toPath(), KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        // The corrected binding routes the node actual to slot 2 (its own output var
        // SO1), leaving the dead long high-half (slot 1) havoced — bound to its own
        // output var LO1, i.e. unconstrained (bcterm.havocCalleeLocals, default on):
        // "(SO0, LO1, SO1, ...". A non-actual slot is havoced, not pinned to 0, so a
        // field-ghost slot cannot be silently assumed 0 (see divergentCallUpdates);
        // for this dead cat-2 half it is verdict-neutral (the slot is never read).
        String koatText = new String(Files.readAllBytes(koat.toPath()), StandardCharsets.UTF_8);
        assertTrue("divergent-call binding must route the node actual past the cat-2 slot",
                koatText.contains("(SO0, LO1, SO1,"));
        assertNotEquals("diverging spin(long, Node) recursion must NOT be proved terminating",
                TerminationResult.TERMINATES,
                new RatiProver().prove(koat));
    }
}
