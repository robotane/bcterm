package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Lock-test for the <em>RaTI-backed clause-(6) drop</em> (residual gap {@code Diff.main}).
 *
 * <pre>{@code  static void dif(int[] a, int[] b, int[] c) { ... nested array loop ... }
 *
 *  public static void main(String[] args) {
 *      dif(new int[20], new int[20], new int[20]);   // straight-line, no loop of its own
 *  } }</pre>
 *
 * {@code main} has a single ITS transition shape: allocate the arrays, then a
 * <em>divergent</em> call edge into {@code dif}'s nested loops (Def 53 clause 6) — there is
 * no return-continuation edge because {@code dif} is void and {@code main} returns
 * immediately. So {@code main}'s only infinite ITS path is that divergent edge, and it
 * stays UNKNOWN even though it has no loop. The cTI-backed {@code .pl} drop cannot help:
 * cTI does not certify {@code dif} (its progress variable goes outside the affine
 * backend's guarded domain, {@code domain=outside}).
 *
 * <p>RaTI <em>does</em> rank {@code dif}'s DEFAULT (worst-case, all-inputs) sub-system, so
 * {@code dif} can never diverge: its divergent edge is infeasible and dropping it keeps the
 * ITS a sound over-approximation while making {@code main} straight-line and trivially
 * terminating. This pins:
 * <ul>
 *   <li>{@code main}'s DEFAULT entry is UNKNOWN on the drop-free ITS;</li>
 *   <li>{@code dif}'s DEFAULT entry proves TERMINATES (so it is a legitimate drop key);</li>
 *   <li>the collecting pass discovers {@code dif} as a divergent-edge candidate;</li>
 *   <li>re-exporting with {@code dif} dropped makes {@code main} prove TERMINATES.</li>
 * </ul>
 * Certification is on the drop-free ITS, so a non-terminating callee (which RaTI could not
 * certify) would never enter the drop set — the YES is sound, not an over-claim.
 */
public class DivergentDropRatiTest {

    private static final String JAR = "benchmarks/tpdb_julia09/Diff.jar";

    private static TerminationResult prove(ItsExporter.Result its, String entry) throws Exception {
        File koat = File.createTempFile("bcterm-drop-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        TerminationResult r = new RatiProver().prove(koat);
        koat.delete();
        return r;
    }

    @Test(timeout = 180000)
    public void diffMainProvenViaRatiBackedDivergentDrop() throws Exception {
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assumeTrue(JAR + " must exist", new File(JAR).exists());

        Program p = ClassFileImporter.fromFile(new File(JAR));   // whole-program (jar) load
        Map<String, String> nameByBase = new HashMap<String, String>();
        for (Method m : p.getMethods().values()) nameByBase.put(m.functorBase(), m.presentationName());

        // Drop-free ITS: main's ONLY outgoing path is the divergent call edge into dif's
        // loops (no return-continuation edge — dif is void, main returns at once). That edge
        // is the sole reason main is UNKNOWN before the drop. Asserted structurally rather
        // than by proving (RaTI grinds for a long time before conceding UNKNOWN on it).
        ItsExporter.Result base = ItsExporter.export(p);
        assertTrue("drop-free ITS must carry a divergent main -> dif edge (main's only path)",
                hasEdge(base, "b_main", "b_dif"));

        // Collecting pass: dif must be discovered as an in-program divergent-edge candidate
        // (it is the legitimate drop key; cTI cannot certify it: domain=outside).
        Set<String> candidates = new LinkedHashSet<String>();
        ItsExporter.export(p, Collections.<String>emptySet(), candidates);
        assertTrue("the collecting pass must find dif as a divergent-edge candidate",
                candidates.contains(method(nameByBase, "dif")));

        // Certify candidates ONCE on the DROP-FREE ITS (so a non-terminating callee can never
        // be dropped), exactly as Main#refineWithDivergentDrop does. dif's DEFAULT (worst-
        // case, all-inputs) sub-system ranks, so it certifies.
        Set<String> droppable = new LinkedHashSet<String>();
        for (String b : candidates) {
            String name = nameByBase.get(b);
            if (name != null && prove(base, base.entryByMethod.get(name)) == TerminationResult.TERMINATES) {
                droppable.add(b);
            }
        }
        assertTrue("dif must be certified droppable (its DEFAULT sub-system ranks)",
                droppable.contains(method(nameByBase, "dif")));

        // Re-export with dif's divergent edge dropped: the main -> dif edge is gone and main
        // ranks (straight-line: allocate arrays, return).
        ItsExporter.Result dropped = ItsExporter.export(p, droppable, null);
        assertFalse("dropping dif must remove the divergent main -> dif edge",
                hasEdge(dropped, "b_main", "b_dif"));
        assertEquals("with dif's divergent edge dropped, main must prove TERMINATES",
                TerminationResult.TERMINATES, prove(dropped, dropped.entryByMethod.get("main")));
    }

    /** Whether the ITS has a transition from a {@code srcPrefix*} location to a {@code tgtPrefix*} one. */
    private static boolean hasEdge(ItsExporter.Result its, String srcPrefix, String tgtPrefix) {
        for (fr.univreunion.bcterm.its.ItsTransition t : its.its.transitions()) {
            if (t.source().name().startsWith(srcPrefix) && t.target().name().startsWith(tgtPrefix)) return true;
        }
        return false;
    }

    /** The {@code functorBase()} whose presentation name is {@code presentation}. */
    private static String method(Map<String, String> nameByBase, String presentation) {
        for (Map.Entry<String, String> e : nameByBase.entrySet()) {
            if (presentation.equals(e.getValue())) return e.getKey();
        }
        throw new AssertionError("no method named " + presentation);
    }

    @Test(timeout = 60000)
    public void droppingIsAMonotoneNoOpWithoutCertifiedCallees() throws Exception {
        assumeTrue(JAR + " must exist", new File(JAR).exists());
        Program p = ClassFileImporter.fromFile(new File(JAR));
        // An empty drop set must reproduce the plain export (no edge removed) — the drop is
        // additive: it only ever removes provably-infeasible edges, never adds behaviour.
        ItsExporter.Result plain = ItsExporter.export(p);
        ItsExporter.Result emptyDrop = ItsExporter.export(p, Collections.<String>emptySet(), null);
        assertEquals("empty drop set must not change the ITS transition count",
                plain.its.transitions().size(), emptyDrop.its.transitions().size());
        assertFalse(plain.its.transitions().isEmpty());
    }
}
