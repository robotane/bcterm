package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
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
 * Lock-test for the array-length-bounded counter loop (D1 of the residual-gaps
 * handoff). {@code LinkedList.main} is
 *
 * <pre>{@code  for (int i = 1; i < args.length; i++) {
 *      list.addToStart(new Entry(args[i], i++));   // ×3, i advances 4×/iteration
 *  } }</pre>
 *
 * an up-counter {@code i} bounded by {@code args.length}, i.e. by the path-length
 * of the array parameter {@code args} (TOPLAS 2010 footnote 2: an array's path-length
 * is its length). It ranks on {@code args.length − i}.
 *
 * <p>It was UNKNOWN because each body call to {@code addToStart} havoc'd the caller
 * local holding {@code args}: the conservative sharing-based survivor test (Def 44
 * US/UL) saw {@code args} may-share with the receiver {@code list} (they reach common
 * {@code String} elements {@code args[i]}, pushed into the list inside {@code Entry}
 * objects), so the receiver-mutation was charged to {@code args} too — and the
 * {@code i < args.length} bound stopped being loop-invariant.
 *
 * <p>An array's length is immutable, so an array-typed caller local <em>survives</em>
 * any call whatever the callee mutates through a shared element. {@code PolyClpRelationBuilder}
 * now exempts such locals from the share set, restoring the loop-invariant bound. This
 * pins the resulting TERMINATES verdict; the companion barrier
 * {@link ScaffoldingNonTerminationTest} guards the over-claiming direction.
 */
public class ArrayLengthBoundTest {

    private static TerminationResult proveMain(String jarPath) throws Exception {
        Program p = ClassFileImporter.fromFile(new File(jarPath));   // whole-program (jar) load
        ItsExporter.Result its = ItsExporter.export(p);
        String entry = entryForMain(its.entryByMethod);
        assertNotNull("no 'main' entry found in " + jarPath, entry);
        File koat = File.createTempFile("bcterm-arraylen-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
        return new RatiProver().prove(koat);
    }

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

    @Test(timeout = 120000)
    public void linkedListMainBoundedByArrayLengthTerminates() throws Exception {
        String jar = "benchmarks/tpdb_julia09/LinkedList.jar";
        assumeTrue("RaTI jar required", RatiProver.isAvailable());
        assumeTrue(jar + " must exist", new File(jar).exists());
        assertEquals("a for(i; i < args.length; …) counter with a body call must rank on "
                        + "args.length − i (the array length is immutable, so it survives the call)",
                TerminationResult.TERMINATES, proveMain(jar));
    }
}
