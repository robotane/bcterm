package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.solver.ComplexityResult;
import fr.univreunion.bcterm.solver.KoatProver;

/**
 * KoAT2 worst-case bound queries over a sub-ITS, extracted from {@link Main}
 * (SMELL-01): print the KoAT system reachable from a chosen start functor to a
 * temp file and ask KoAT2 for a complexity bound. Used by the {@code --complexity}
 * verdict annotation, the grouped report's {@code O(n)} notes, and the Plan A
 * closed-world numeric tier (where the finite bound IS the termination proof).
 */
final class KoatBounds {

    private KoatBounds() {}

    /** Prints the method's reachable KoAT ITS (from its open-world entry), runs KoAT2 for a
     *  complexity bound. */
    static ComplexityResult complexityOf(KoatProver koat,
            ItsExporter.Result its, String method) {
        if (its == null) return ComplexityResult.UNAVAILABLE;
        return complexityForEntry(koat, its, its.entryByMethod.get(method));
    }

    /** Runs KoAT2 on the sub-ITS reachable from the explicit start functor {@code entry}.
     *  Unlike {@link #complexityOf}, the caller chooses WHICH entry — the open-world entry
     *  for an unconditional proof, but the GUARANTEED (closed-world) or acyclic-input entry
     *  for a conditional one, where the open-world entry would be unbounded ({@code inf}). */
    static ComplexityResult complexityForEntry(KoatProver koat,
            ItsExporter.Result its, String entry) {
        if (its == null || entry == null) return ComplexityResult.UNAVAILABLE;
        try {
            File f = File.createTempFile("bcterm-cx-", ".koat");
            Files.write(f.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            ComplexityResult c = koat.analyse(f);
            f.delete();
            return c;
        } catch (IOException e) {
            return ComplexityResult.UNAVAILABLE;
        }
    }

    /** As {@link #complexityForEntry}, but with KoAT's control-flow refinement ({@code --cfr pe})
     *  enabled — required for a closed-world numeric entry, whose guard must be propagated into
     *  the loop as an invariant for the bound to be finite (see {@link KoatProver#analyse(File, boolean)}). */
    static ComplexityResult complexityForEntryCfr(KoatProver koat,
            ItsExporter.Result its, String entry) {
        if (its == null || entry == null) return ComplexityResult.UNAVAILABLE;
        try {
            File f = File.createTempFile("bcterm-cxn-", ".koat");
            Files.write(f.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            ComplexityResult c = koat.analyse(f, true);
            f.delete();
            return c;
        } catch (IOException e) {
            return ComplexityResult.UNAVAILABLE;
        }
    }
}
