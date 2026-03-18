package fr.univreunion.bcterm.solver;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import java.io.File;

import org.junit.Test;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.rati.rank.KoatParser;

/**
 * Verdict-neutrality lock for the object handoff ({@link RatiItsBridge}). The proof
 * phase now hands RaTI a typed ITS object instead of serialising it to KoAT text and
 * re-parsing it. This test proves the translation is faithful <em>by construction</em>:
 * for every corpus method, the RaTI ITS the bridge builds is the <b>byte-identical
 * object</b> the text round-trip produces, i.e.
 * {@code toRati(its, entry)} equals {@code KoatParser.parse(KoatPrinter.print(its, entry)).its}
 * (compared via their {@code toString} dumps — locations with their formals, transitions
 * with updates, guards, cost and the supported marker). If they match, a verdict obtained
 * through the object path cannot differ from the forked / text path, since {@code RankMain}
 * runs the identical cascade on the identical system.
 *
 * <p>Now that RaTI is a compile dependency the comparison is direct (no reflective child
 * loader): both {@code its.*} packages and {@code KoatParser} are on the classpath.
 */
public class RatiItsBridgeFidelityTest {

    private static final String[] FIXTURES = {
        "target/classes/fr/univreunion/bcterm/examples/IntLoop.class",
        "target/classes/fr/univreunion/bcterm/examples/Exc.class",
        "target/classes/fr/univreunion/bcterm/examples/NumericLoops.class",
        "target/classes/fr/univreunion/bcterm/examples/hotmoka/SimplePyramid.class",
    };

    @Test
    public void objectHandoffEqualsTextRoundTrip() throws Exception {
        int methodsChecked = 0;
        for (String path : FIXTURES) {
            File f = new File(path);
            if (!f.exists()) continue;
            Program p = ClassFileImporter.fromFile(f);
            ItsExporter.Result res = ItsExporter.export(p);
            for (String method : res.entryByMethod.keySet()) {
                String entry = res.entryByMethod.get(method);
                if (entry == null) continue;

                // What the text path builds: print, then parse with RaTI's own parser.
                String koat = fr.univreunion.bcterm.its.KoatPrinter.print(res.its, entry);
                fr.univreunion.rati.its.IntegerTransitionSystem viaText =
                        KoatParser.parse(koat).its;

                // What the object path builds: translate directly, no text.
                fr.univreunion.rati.its.IntegerTransitionSystem viaObject =
                        RatiItsBridge.toRati(res.its, entry);

                assertEquals("object handoff must equal the KoAT round-trip for " + method,
                        viaText.toString(), viaObject.toString());
                methodsChecked++;
            }
        }
        assumeTrue("no corpus fixtures on disk (build first)", methodsChecked > 0);
    }
}
