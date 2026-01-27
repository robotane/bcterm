package fr.univreunion.bcterm.solver;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.loader.ClassFileImporter;
import fr.univreunion.bcterm.program.Program;

/**
 * End-to-end lock for the formal-certification path: a method RaTI proves
 * terminating must have its path-length ITS exported as a CPF certificate and
 * machine-checked {@code CERTIFIED} by CeTA (RaTI {@code --cpf} → CeTA). This is the
 * full chain bytecode → ITS → KoAT → CPF → CeTA, the assurance step beyond the
 * empirical RaTI↔iRF cross-check.
 *
 * <p>Skips cleanly when the CeTA binary (fetch with {@code solvers/ceta/fetch.sh}) or
 * the RaTI jar is absent, so the suite stays green on a machine without them.
 */
public class CetaCertificationTest {

    private static final String CLASS =
            "target/classes/fr/univreunion/bcterm/examples/CertDemo.class";
    private static final String MULTIPHASE =
            "target/classes/fr/univreunion/bcterm/examples/MultiphaseLoop.class";

    private CetaProver.CetaResult certify(String classFile, String method) throws Exception {
        Program p = ClassFileImporter.fromFile(new File(classFile));
        ItsExporter.Result its = ItsExporter.export(p);
        File koat = File.createTempFile("bcterm-ceta-", ".koat");
        Files.write(koat.toPath(),
                KoatPrinter.print(its.its, its.entryByMethod.get(method)).getBytes(StandardCharsets.UTF_8));
        try {
            return new CetaProver().certify(koat);
        } finally {
            koat.delete();
        }
    }

    /** A bounded down-counter: RaTI proves it, the exporter emits a CPF, CeTA certifies it. */
    @Test(timeout = 180000)
    public void countdownIsCertifiedByCeta() throws Exception {
        assumeTrue("CeTA binary + RaTI jar required (solvers/ceta/fetch.sh)", CetaProver.isAvailable());
        assumeTrue("CertDemo.class must exist (run mvn compile first)", new File(CLASS).exists());
        assertEquals("CeTA must machine-check RaTI's termination proof of a bounded counter",
                CetaProver.CetaResult.CERTIFIED, certify(CLASS, "countdown"));
    }

    /**
     * A two-phase loop ({@code while(x>0){x=x+y; y=y-1;}}) has no single lexicographic
     * linear ranking — only a multiphase (MΦRF) one. The exporter splits the loop by
     * its MΦRF phase boundary and emits an ordered per-phase {@code transitionRemoval}
     * chain that CeTA machine-checks, certifying a verdict no LRF could.
     */
    @Test(timeout = 180000)
    public void twoPhaseMultiphaseIsCertifiedByCeta() throws Exception {
        assumeTrue("CeTA binary + RaTI jar required (solvers/ceta/fetch.sh)", CetaProver.isAvailable());
        assumeTrue("MultiphaseLoop.class must exist (run mvn compile first)", new File(MULTIPHASE).exists());
        assertEquals("CeTA must machine-check RaTI's multiphase (MΦRF) proof via the phase-split export",
                CetaProver.CetaResult.CERTIFIED, certify(MULTIPHASE, "twoPhase"));
    }
}
