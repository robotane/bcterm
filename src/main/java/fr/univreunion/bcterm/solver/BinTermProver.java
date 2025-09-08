package fr.univreunion.bcterm.solver;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Termination prover backed by cTI (Mesnard & Payet, Université de La Réunion).
 *
 * cTI is a constraint-based Termination Inference tool for CLP programs.
 * It uses convex polyhedra, local/global affine ranking functions, and
 * binary unfoldings to infer termination conditions.
 *
 * Reference: Spoto, Mesnard, Payet — TOPLAS 2010, Section 7-8.
 *
 * Configuration (checked in order):
 *   1. Environment variable CTI_DIR  → path to the cTI src/ directory
 *   2. solvers/cti/src/ in the current working directory (default after submodule init)
 */
public class BinTermProver implements TerminationProver {

    private static final int TIMEOUT_SECONDS = 120;

    @Override
    public String name() {
        return "cTI";
    }

    @Override
    public TerminationResult prove(File plFile, String mainPredicate) {
        String swipl = SwiPlProver.findSwipl();
        if (swipl == null) {
            System.err.println("[cTI] swipl not found on PATH. Set SWIPL=/path/to/swipl.");
            return TerminationResult.NOT_AVAILABLE;
        }
        File ctiSrc = findCtiSrc();
        if (ctiSrc == null) {
            System.err.println("[cTI] cTI not found. Run: git submodule update --init solvers/cti");
            System.err.println("[cTI] Or set CTI_DIR=/path/to/cti/src");
            return TerminationResult.NOT_AVAILABLE;
        }
        return runCti(swipl, ctiSrc, plFile, mainPredicate);
    }

    // -------------------------------------------------------------------------

    public static File findCtiSrc() {
        String env = System.getenv("CTI_DIR");
        if (env != null) {
            File f = new File(env);
            if (f.isDirectory() && new File(f, "main.pl").exists()) return f.getAbsoluteFile();
        }
        File f = new File("solvers/cti/src");
        if (f.isDirectory() && new File(f, "main.pl").exists()) return f.getAbsoluteFile();
        return null;
    }

    private TerminationResult runCti(String swipl, File ctiSrc, File plFile, String mainPredicate) {
        String absPath = escape(plFile.getAbsolutePath());
        // Run from cTI src/ so use_module(main) resolves to src/main.pl.
        // Verdict: TERMINATES iff cTI's term-condition Cond for the predicate is
        // not the integer 0. cTI's term condition is a boolean function of the
        // argument sizes: Cond=1 means "always terminates", Cond=0 means "cannot
        // be proved terminating" (potential divergence), and a non-zero symbolic
        // Cond (e.g. a free size variable) means "terminates when that argument is
        // finite" — which always holds for path-length data, since every
        // reference has a finite path length. Hence Cond \== 0 is the faithful
        // reading. (Genuine non-termination yields Cond=0 here once the CLP
        // encoding is well-formed; see PolyClpRelationBuilder's loop handling.)
        String goal = String.format(
            "use_module(main), " +
            "file_termconds('%s', TCs), " +
            "(member(predicate_term_condition(H,Cond), TCs), functor(H,'%s',_), " +
            "Cond \\== 0 " +
            "-> write(terminates) ; write(unknown)), nl, halt.",
            absPath, mainPredicate
        );
        try {
            ProcessBuilder pb = new ProcessBuilder(swipl, "-q", "-g", goal, "-t", "halt(1)");
            pb.directory(ctiSrc);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                System.err.println("[cTI] timeout after " + TIMEOUT_SECONDS + "s");
                return TerminationResult.UNKNOWN;
            }
            String output = new String(p.getInputStream().readAllBytes()).trim().toLowerCase();
            if (output.contains("terminates")) return TerminationResult.TERMINATES;
            if (output.contains("unknown"))    return TerminationResult.UNKNOWN;
            System.err.println("[cTI] unexpected output: " + output);
            return TerminationResult.UNKNOWN;
        } catch (IOException | InterruptedException e) {
            System.err.println("[cTI] error: " + e.getMessage());
            return TerminationResult.ERROR;
        }
    }

    /**
     * Computes the termination verdict of <em>every</em> predicate in
     * {@code plFile} in a single cTI invocation (cTI analyses the whole program
     * once, so this is far cheaper than one {@link #prove} call per predicate).
     *
     * @return predicate functor → verdict; empty when cTI/swipl is unavailable
     *         or times out. Uses the same {@code Cond \== 0} reading as
     *         {@link #prove} (a symbolic non-zero Cond is conditional
     *         termination, which holds for finite path-length data).
     */
    public java.util.Map<String, TerminationResult> proveAll(File plFile) {
        java.util.Map<String, TerminationResult> out =
                new java.util.LinkedHashMap<String, TerminationResult>();
        String swipl = SwiPlProver.findSwipl();
        File ctiSrc = findCtiSrc();
        if (swipl == null || ctiSrc == null) return out;

        String absPath = escape(plFile.getAbsolutePath());
        String goal = String.format(
            "use_module(main), file_termconds('%s', TCs), " +
            "forall(member(predicate_term_condition(H,Cond), TCs), " +
            "(functor(H,N,_), (Cond \\== 0 -> V=terminates ; V=unknown), " +
            "format('TC ~w ~w~n', [N, V]))), nl, halt.",
            absPath
        );
        try {
            ProcessBuilder pb = new ProcessBuilder(swipl, "-q", "-g", goal, "-t", "halt(1)");
            pb.directory(ctiSrc);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                System.err.println("[cTI] timeout after " + TIMEOUT_SECONDS + "s");
                return out;
            }
            String output = new String(p.getInputStream().readAllBytes());
            for (String line : output.split("\\R")) {
                line = line.trim();
                if (!line.startsWith("TC ")) continue;        // skip cTI's % log lines
                String[] parts = line.split("\\s+");
                if (parts.length < 3) continue;
                TerminationResult v = "terminates".equals(parts[2])
                        ? TerminationResult.TERMINATES : TerminationResult.UNKNOWN;
                // A predicate has one term-condition; if duplicates ever appear,
                // keep the conservative (UNKNOWN) reading.
                if (out.get(parts[1]) != TerminationResult.UNKNOWN) out.put(parts[1], v);
            }
        } catch (IOException | InterruptedException e) {
            System.err.println("[cTI] error: " + e.getMessage());
        }
        return out;
    }

    private static String escape(String path) {
        return path.replace("\\", "\\\\").replace("'", "\\'");
    }
}
