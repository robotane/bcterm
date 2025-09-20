package fr.univreunion.bcterm.clp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Step 2 of the Def 50/51 chantier: the opt-in {@code extend^PL} call encoding
 * ({@link PolyClpRelationBuilder#extendPlCalls}) bakes the callee summary into
 * the block polyhedron and emits a single complete-call clause instead of the
 * CLP delegation (clause 5 {@code m_callee} + {@code _ft}).
 *
 * <p>Two properties are checked on {@code ReturnValueCases} (a method that calls
 * the value-returning {@code getTail()} and walks its result):
 * <ol>
 *   <li>the opt-in actually fires — the exported program has strictly fewer
 *       {@code _ft} fallthrough predicates than under delegation;</li>
 *   <li>it preserves termination — cTI still proves {@code main_use_get_tail}
 *       and {@code main_last_tail} terminating with the call inlined.</li>
 * </ol>
 */
public class ExtendPlCallsTest {

    private static Program load() throws Exception {
        File f = new File("target/classes/fr/univreunion/bcterm/examples/ReturnValueCases.class");
        assumeTrue("ReturnValueCases.class must exist (run mvn compile first)", f.exists());
        return ClassFileImporter.fromFile(f);
    }

    private static int countFt(String clp) {
        int n = 0, i = 0;
        while ((i = clp.indexOf("_ft", i)) >= 0) { n++; i += 3; }
        return n;
    }

    @Test
    public void optInRemovesFallthroughPredicates() throws Exception {
        Program p = load();

        String delegated = ClpPlExporter.export(p);            // flag off
        String inlined;
        boolean saved = PolyClpRelationBuilder.extendPlCalls;
        PolyClpRelationBuilder.extendPlCalls = true;
        try {
            inlined = ClpPlExporter.export(p);
        } finally {
            PolyClpRelationBuilder.extendPlCalls = saved;
        }

        assertTrue("opt-in must fire: fewer _ft predicates than delegation ("
                        + countFt(inlined) + " vs " + countFt(delegated) + ")",
                countFt(inlined) < countFt(delegated));
    }

    @Test
    public void optInPreservesTermination() throws Exception {
        assumeTrue("cTI required", BinTermProver.findCtiSrc() != null);
        Program p = load();

        String inlined;
        boolean saved = PolyClpRelationBuilder.extendPlCalls;
        PolyClpRelationBuilder.extendPlCalls = true;
        try {
            inlined = ClpPlExporter.export(p);
        } finally {
            PolyClpRelationBuilder.extendPlCalls = saved;
        }
        File plFile = File.createTempFile("bcterm-extendpl-", ".pl");
        Files.write(plFile.toPath(), inlined.getBytes(StandardCharsets.UTF_8));

        BinTermProver prover = new BinTermProver();
        assertEquals("main_use_get_tail terminates under extend^PL inlining",
                TerminationResult.TERMINATES, prover.prove(plFile, "m_main_use_get_tail"));
        assertEquals("main_last_tail terminates under extend^PL inlining",
                TerminationResult.TERMINATES, prover.prove(plFile, "m_main_last_tail"));
    }
}
