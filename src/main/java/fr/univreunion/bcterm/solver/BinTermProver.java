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
        // Run from cTI src/ so use_module(main) resolves to src/main.pl
        // Verdict: TERMINATES iff cTI computed a term-condition Cond for the main
        // predicate that is BOUND and not the integer 0. The nonvar(Cond) guard is
        // a soundness safety net: cTI leaves Cond as a free variable for predicates
        // whose level-mapping it could not resolve, and an unbound Cond would
        // otherwise satisfy "Cond \== 0" and be misread as terminating.
        String goal = String.format(
            "use_module(main), " +
            "file_termconds('%s', TCs), " +
            "(member(predicate_term_condition(H,Cond), TCs), functor(H,'%s',_), " +
            "nonvar(Cond), Cond \\== 0 " +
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

    private static String escape(String path) {
        return path.replace("\\", "\\\\").replace("'", "\\'");
    }
}
