package fr.univreunion.bcterm.solver;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

/**
 * Basic CLP(PL) validator backed by SWI-Prolog + library(clpq).
 *
 * This is NOT a termination prover — it verifies that the generated CLP(PL)
 * program is syntactically and semantically valid and can be loaded by
 * SWI-Prolog's CLP(Q) library. Use BinTermProver for actual termination proofs.
 *
 * Returns TERMINATES if the program loads cleanly (no errors), UNKNOWN otherwise.
 * A clean load is a necessary (but not sufficient) condition for termination.
 */
public class SwiPlProver implements TerminationProver {

    private static final int TIMEOUT_SECONDS = 30;

    @Override
    public String name() {
        return "SWI-Prolog/CLP(Q)";
    }

    @Override
    public TerminationResult prove(File plFile, String mainPredicate) {
        String swipl = findSwipl();
        if (swipl == null) return TerminationResult.NOT_AVAILABLE;

        try {
            // Prepend CLP(Q) module declaration and consult the generated .pl
            File tmp = File.createTempFile("bcterm_", ".pl");
            tmp.deleteOnExit();
            String preamble = ":- use_module(library(clpq)).\n";
            Files.writeString(tmp.toPath(),
                    preamble + Files.readString(plFile.toPath()));

            ProcessBuilder pb = new ProcessBuilder(
                swipl, "-q",
                "-g", "consult('" + escape(tmp.getAbsolutePath()) + "'), write(ok), nl, halt.",
                "-t", "halt(1)"
            );
            pb.redirectErrorStream(true);
            Process p = pb.start();

            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                System.err.println("[SWI-Prolog] timeout loading " + plFile.getName());
                return TerminationResult.UNKNOWN;
            }

            String output = new String(p.getInputStream().readAllBytes()).trim();
            int exit = p.exitValue();

            if (exit == 0 && output.contains("ok")) {
                System.out.println("[SWI-Prolog] " + plFile.getName()
                        + " loaded cleanly with CLP(Q) — syntax valid, termination not proved.");
                return TerminationResult.UNKNOWN;
            }
            System.err.println("[SWI-Prolog] errors loading " + plFile.getName() + ":\n" + output);
            return TerminationResult.ERROR;

        } catch (IOException | InterruptedException e) {
            return TerminationResult.ERROR;
        }
    }

    /** Find the swipl executable on PATH or via SWIPL env var. */
    static String findSwipl() {
        String env = System.getenv("SWIPL");
        if (env != null && new File(env).canExecute()) return env;
        String path = System.getenv("PATH");
        if (path != null) {
            for (String dir : path.split(File.pathSeparator)) {
                File f = new File(dir, "swipl");
                if (f.canExecute()) return f.getAbsolutePath();
            }
        }
        return null;
    }

    private static String escape(String p) {
        return p.replace("\\", "\\\\").replace("'", "\\'");
    }
}
