package fr.univreunion.bcterm.solver;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

/**
 * Termination prover backed by BinTerm (Mesnard & Payet, Université de La Réunion).
 *
 * BinTerm is a Prolog program that proves termination of CLP(PL) programs using:
 *   - convex polyhedra + local affine ranking functions
 *   - monotonicity constraints + binary unfoldings
 *   - global affine ranking functions over SCCs (linear programming)
 *
 * Reference: Spoto, Mesnard, Payet — TOPLAS 2010, Section 7-8.
 *
 * Configuration (checked in order):
 *   1. Environment variable BINTERM_PL  → path to binterm.pl (run via swipl)
 *   2. Environment variable BINTERM_EXE → path to a standalone binterm executable
 *   3. "binterm" on PATH
 *   4. "binterm.pl" in the current directory (run via swipl)
 */
public class BinTermProver implements TerminationProver {

    /** Timeout for a single BinTerm run (seconds). */
    private static final int TIMEOUT_SECONDS = 120;

    @Override
    public String name() {
        return "BinTerm";
    }

    @Override
    public TerminationResult prove(File plFile, String mainPredicate) {
        // Locate BinTerm
        File bintermPl = findBinTermPl();
        if (bintermPl != null) {
            return runViaProlog(bintermPl, plFile, mainPredicate);
        }
        String bintermExe = findBinTermExe();
        if (bintermExe != null) {
            return runExe(bintermExe, plFile, mainPredicate);
        }
        return TerminationResult.NOT_AVAILABLE;
    }

    // -------------------------------------------------------------------------

    private File findBinTermPl() {
        String env = System.getenv("BINTERM_PL");
        if (env != null) {
            File f = new File(env);
            if (f.exists()) return f;
        }
        File local = new File("binterm.pl");
        if (local.exists()) return local;
        return null;
    }

    private String findBinTermExe() {
        String env = System.getenv("BINTERM_EXE");
        if (env != null && new File(env).exists()) return env;
        // Check PATH
        String path = System.getenv("PATH");
        if (path != null) {
            for (String dir : path.split(File.pathSeparator)) {
                File f = new File(dir, "binterm");
                if (f.exists() && f.canExecute()) return f.getAbsolutePath();
            }
        }
        return null;
    }

    private TerminationResult runViaProlog(File bintermPl, File plFile, String mainPredicate) {
        String swipl = SwiPlProver.findSwipl();
        if (swipl == null) {
            System.err.println("[BinTerm] swipl not found — cannot run binterm.pl");
            return TerminationResult.NOT_AVAILABLE;
        }
        // Build a wrapper goal: load the CLP program, run BinTerm on it
        // BinTerm expects to be called as: binterm(Program, Result)
        // The exact API depends on BinTerm's implementation; adapt as needed.
        String goal = String.format(
            "use_module(library(clpq)), " +
            "consult('%s'), " +
            "consult('%s'), " +
            "(binterm('%s', true) -> write(terminates) ; write(unknown)), nl, halt.",
            escape(bintermPl.getAbsolutePath()),
            escape(plFile.getAbsolutePath()),
            mainPredicate
        );
        return runProlog(swipl, goal);
    }

    private TerminationResult runExe(String exe, File plFile, String mainPredicate) {
        try {
            ProcessBuilder pb = new ProcessBuilder(exe,
                    plFile.getAbsolutePath(), mainPredicate);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return TerminationResult.UNKNOWN;
            }
            String output = new String(p.getInputStream().readAllBytes()).trim().toLowerCase();
            if (output.contains("terminates") || output.contains("true")) {
                return TerminationResult.TERMINATES;
            }
            return TerminationResult.UNKNOWN;
        } catch (IOException | InterruptedException e) {
            return TerminationResult.ERROR;
        }
    }

    private TerminationResult runProlog(String swipl, String goal) {
        try {
            ProcessBuilder pb = new ProcessBuilder(swipl, "-q", "-g", goal, "-t", "halt(1)");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return TerminationResult.UNKNOWN;
            }
            String output = new String(p.getInputStream().readAllBytes()).trim().toLowerCase();
            if (output.contains("terminates")) return TerminationResult.TERMINATES;
            if (output.contains("unknown"))    return TerminationResult.UNKNOWN;
            return TerminationResult.UNKNOWN;
        } catch (IOException | InterruptedException e) {
            return TerminationResult.ERROR;
        }
    }

    private static String escape(String path) {
        return path.replace("\\", "\\\\").replace("'", "\\'");
    }
}
