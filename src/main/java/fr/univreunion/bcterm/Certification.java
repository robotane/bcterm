package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.CetaProver;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Formal certification pass ({@code --certify}), extracted from {@link Main}
 * (SMELL-01): for every method RaTI proves terminating, export a CPF certificate
 * and have CeTA (Isabelle/HOL-verified) machine-check it. Read-only assurance —
 * it prints a per-method verdict and a tally, changing nothing.
 */
final class Certification {

    private Certification() {}

    /**
     * Formal certification pass (--certify): for every method RaTI proves terminating,
     * export a CPF certificate and have CeTA machine-check it. Read-only assurance — it
     * prints a per-method verdict and a tally, changing nothing. {@code CERTIFIED} is a
     * formally verified proof the path-length ITS terminates; {@code REJECTED} flags an
     * exporter / ranking-soundness bug; {@code NOT_EXPORTABLE} is a proof technique the
     * CPF exporter does not yet encode (loop summary / multiphase / disjunctive).
     */
    static void run(Program program, ItsExporter.Result its, String methodFilter) {
        System.out.println("=== Formal termination certification (RaTI -> CeTA) ===");
        if (its == null) { System.out.println("[certify] no ITS available; aborting."); return; }
        if (!CetaProver.isAvailable()) {
            System.out.println("[certify] CeTA unavailable — fetch it with solvers/ceta/fetch.sh and build "
                    + "the RaTI submodule (git submodule update --init && mvn -f solvers/rati package). Aborting.");
            return;
        }
        RatiProver rati = new RatiProver();
        CetaProver ceta = new CetaProver();
        int cert = 0, rej = 0, noexp = 0, other = 0, yes = 0, audited = 0;
        for (Method m : program.getMethods().values()) {
            if (methodFilter != null && !m.getName().equals(methodFilter)) continue;
            if (m.isUnsupported()) continue;
            String entry = its.entryByMethod.get(m.presentationName());
            if (entry == null) continue;
            // When the default (worst-case) context is not provable, fall back to the
            // closed-world guaranteed-context functor — an unconditional whole-program
            // proof (Sharing.iter). Certifying it certifies the program's use of the method.
            String guaranteed = its.guaranteedEntryByMethod.get(m.presentationName());
            audited++;
            try {
                File koat = File.createTempFile("bcterm-certify-", ".koat");
                Files.write(koat.toPath(),
                        KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
                // Only methods RaTI proves terminating have something to certify.
                if (rati.prove(koat) != TerminationResult.TERMINATES) {
                    if (guaranteed != null) {
                        Files.write(koat.toPath(),
                                KoatPrinter.print(its.its, guaranteed).getBytes(StandardCharsets.UTF_8));
                    }
                    if (guaranteed == null || rati.prove(koat) != TerminationResult.TERMINATES) {
                        koat.delete();
                        System.out.printf("[certify] %-40s -> (not proved terminating; nothing to certify)%n",
                                m.displayName());
                        continue;
                    }
                }
                yes++;
                CetaProver.CetaResult r = ceta.certify(koat);
                koat.delete();
                switch (r) {
                    case CERTIFIED:      cert++;  break;
                    case REJECTED:       rej++;   break;
                    case NOT_EXPORTABLE: noexp++; break;
                    default:             other++; break;
                }
                System.out.printf("[certify] %-40s -> %s%n", m.displayName(), r);
            } catch (IOException e) {
                other++;
                System.out.printf("[certify] %-40s -> ERROR (%s)%n", m.displayName(), e.getMessage());
            }
        }
        System.out.println("-------------------------------------------------------------------------");
        System.out.printf("[certify] audited %d method(s); %d proved terminating: "
                + "CERTIFIED=%d REJECTED=%d not-exportable=%d other=%d%n",
                audited, yes, cert, rej, noexp, other);
        if (rej > 0)
            System.out.println("[certify] REJECTED: CeTA refused a certificate RaTI produced — an exporter "
                    + "or ranking-soundness bug to review.");
        else if (yes > 0 && cert == yes)
            System.out.println("[certify] OK: every termination verdict is formally machine-checked by CeTA.");
        else if (noexp > 0)
            System.out.println("[certify] NOTE: " + noexp + " terminating method(s) use a proof shape the CPF "
                    + "exporter does not yet encode (sound, just uncertified).");
    }
}
