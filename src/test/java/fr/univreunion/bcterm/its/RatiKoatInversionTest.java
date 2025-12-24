package fr.univreunion.bcterm.its;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Collection;
import java.util.List;

import org.junit.Test;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;

/**
 * Cross-repo inversion guard (audit A4). BCTerm's {@link KoatPrinter} and RaTI's
 * {@code KoatParser} are the two ends of the KoAT wire format, living in separate
 * repos ({@code its/} + {@code KoatPrinter} are byte-identical copies modulo
 * package, with zero build-time coupling — RaTI is spawned as a subprocess). If
 * the printer drifts from what the parser accepts, every RaTI verdict silently
 * degrades to ERROR/UNKNOWN. This test closes that gap: it prints real corpus
 * methods with BCTerm's printer and feeds the text to RaTI's actual parser
 * (loaded from {@code solvers/rati/target/rati.jar} at runtime, so the BCTerm
 * build stays decoupled), asserting the format round-trips — parse succeeds, the
 * synthetic {@code koat_init} start is recovered, and the entry location is
 * present. Skipped (not failed) when the RaTI jar has not been built.
 */
public class RatiKoatInversionTest {

    private static final String[] FIXTURES = {
        "target/classes/fr/univreunion/bcterm/examples/IntLoop.class",
        "target/classes/fr/univreunion/bcterm/examples/Exc.class",
        "target/classes/fr/univreunion/bcterm/examples/NumericLoops.class",
        "target/classes/fr/univreunion/bcterm/examples/hotmoka/SimplePyramid.class",
    };

    @Test
    public void bctermPrintedKoatParsesInRati() throws Exception {
        File ratiJar = ratiJar();
        assumeTrue("RaTI jar required (mvn package in solvers/rati)", ratiJar.isFile());

        try (URLClassLoader cl = new URLClassLoader(
                new URL[]{ratiJar.toURI().toURL()}, getClass().getClassLoader())) {
            Class<?> parserClass = Class.forName("fr.univreunion.rati.rank.KoatParser", true, cl);
            Method parse = parserClass.getMethod("parse", String.class);

            int methodsChecked = 0;
            for (String path : FIXTURES) {
                File f = new File(path);
                if (!f.exists()) continue;
                Program p = ClassFileImporter.fromFile(f);
                ItsExporter.Result res = ItsExporter.export(p);
                for (String method : res.entryByMethod.keySet()) {
                    String entry = res.entryByMethod.get(method);
                    if (entry == null) continue;
                    String koat = KoatPrinter.print(res.its, entry);

                    Object parsed = parse.invoke(null, koat);   // RaTI KoatParser.Parsed
                    assertNotNull("RaTI parsed nothing for " + method, parsed);

                    String start = (String) parsed.getClass().getField("start").get(parsed);
                    assertEquals("start functor must round-trip to the synthetic init ("
                            + method + ")", "koat_init", start);

                    Object its = parsed.getClass().getField("its").get(parsed);
                    List<?> transitions = (List<?>) its.getClass().getMethod("transitions").invoke(its);
                    assertTrue("parsed ITS must have the init rule + body (" + method + ")",
                            transitions.size() >= 1);
                    Object initLoc = its.getClass().getMethod("location", String.class)
                            .invoke(its, "koat_init");
                    assertNotNull("koat_init location must be reconstructed (" + method + ")", initLoc);
                    Collection<?> locations = (Collection<?>) its.getClass()
                            .getMethod("locations").invoke(its);
                    assertTrue("entry location must be present (" + method + ")",
                            locations.size() >= 2);
                    methodsChecked++;
                }
            }
            assumeTrue("no corpus fixtures on disk", methodsChecked > 0);
        }
    }

    private static File ratiJar() {
        String override = System.getProperty("bcterm.ratiJar");
        if (override != null) return new File(override).getAbsoluteFile();
        return new File("solvers/rati/target/rati.jar").getAbsoluteFile();
    }
}
