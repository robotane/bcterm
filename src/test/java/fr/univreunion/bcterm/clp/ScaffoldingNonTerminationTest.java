package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

import org.junit.Test;

import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Soundness barrier for the "scaffolding" residual UNKNOWNs (Family C of the
 * corpus triage). These Julia09 benchmarks were once catalogued as an abstraction
 * gap to close — but they are in fact <em>genuinely non-terminating</em> programs,
 * confirmed empirically by running them to a timeout:
 *
 * <ul>
 *   <li>{@code Init.main} — {@code new A} / {@code putstatic A.f} trigger {@code A}'s
 *       constructor ({@code while (true) {}}, a {@code goto} self-loop) and its
 *       static initialiser ({@code while (i == 0) {}} with {@code i} pinned to 0).</li>
 *   <li>{@code Exc1.main} — {@code i++} guarded by {@code i <= 10}; once {@code i}
 *       reaches 11 the body throws an NPE that the handler catches and re-enters the
 *       loop <em>without changing i</em>, so it spins forever at {@code i == 11}.</li>
 *   <li>{@code Exc2.main} — same fixed-point at {@code i == 11} (the {@code i >= 20}
 *       exit is never reached past the throwing region).</li>
 *   <li>{@code Exc4.main} — {@code i--} then {@code i += 2} (net {@code +1}) until the
 *       throwing region, where the handler's {@code i++} exactly cancels the {@code i--}
 *       and the loop sticks at {@code i == 12}.</li>
 *   <li>{@code Continue.main} — {@code while (i < 20) { if (i <= 10) continue; i++; }}.
 *       At {@code i == 0} the guard {@code i <= 10} holds, so {@code continue} jumps
 *       back to the test <em>before reaching the {@code i++}</em>; {@code i} never
 *       advances and the loop spins forever. The Julia09 source comment says it
 *       outright: "The call to main() does not terminate." (Not scaffolding, but the
 *       same kind of residual UNKNOWN — a genuine non-terminator pinned here too.)</li>
 * </ul>
 *
 * Because BCTerm is a <em>terminator</em> (it answers TERMINATES or UNKNOWN, never
 * "does not terminate"), UNKNOWN is the correct and sound verdict here — there is
 * nothing to "close". This test pins that: any future abstraction change that made
 * one of these report TERMINATES would be an <em>unsoundness regression</em>, since
 * the program provably does not terminate.
 */
public class ScaffoldingNonTerminationTest {

    private static TerminationResult proveMain(String jarPath) throws Exception {
        Program p = ClassFileImporter.fromFile(new File(jarPath));   // whole-program (jar) load
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = entryForMain(its.entryByMethod);
        assertNotNull("no 'main' entry found in " + jarPath, entry);
        File koat = File.createTempFile("bcterm-scaffolding-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        return new RatiProver().prove(koat);
    }

    /** presentationName renders a unique name bare ("main"); fall back to a key scan. */
    private static String entryForMain(Map<String, String> entryByMethod) {
        String byBare = entryByMethod.get("main");
        if (byBare != null) {
            return byBare;
        }
        for (Map.Entry<String, String> e : entryByMethod.entrySet()) {
            String k = e.getKey();
            if (k.equals("main") || k.endsWith(".main") || k.startsWith("main(")
                    || k.contains(".main(")) {
                return e.getValue();
            }
        }
        return null;
    }

    private void barrier(String jar) throws Exception {
        File f = new File(jar);
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assumeTrue(jar + " must exist", f.exists());
        assertNotEquals(jar + ": a genuinely non-terminating program must NOT be proved terminating",
                TerminationResult.TERMINATES, proveMain(jar));
    }

    /** {@code new A} drives A's infinite constructor / static initialiser. */
    @Test(timeout = 120000)
    public void initStaysUnknown() throws Exception {
        barrier("benchmarks/tpdb_julia09/Init.jar");
    }

    /** Caught NPE re-enters the loop without progress; spins at i == 11. */
    @Test(timeout = 120000)
    public void exc1StaysUnknown() throws Exception {
        barrier("benchmarks/tpdb_julia09/Exc1.jar");
    }

    /** Same fixed-point as Exc1; the i >= 20 exit is never reached. */
    @Test(timeout = 120000)
    public void exc2StaysUnknown() throws Exception {
        barrier("benchmarks/tpdb_julia09/Exc2.jar");
    }

    /** Handler's i++ cancels the body's i--; sticks at i == 12. */
    @Test(timeout = 120000)
    public void exc4StaysUnknown() throws Exception {
        barrier("benchmarks/tpdb_julia09/Exc4.jar");
    }

    /** {@code continue} before the {@code i++} keeps i pinned at 0; spins forever. */
    @Test(timeout = 120000)
    public void continueStaysUnknown() throws Exception {
        barrier("benchmarks/tpdb_julia09/Continue.jar");
    }
}
