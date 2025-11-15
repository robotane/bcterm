package fr.univreunion.bcterm.solver;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Termination prover backed by <b>RaTI</b> (Ranking-based Termination Inference,
 * <a href="https://github.com/robotane/rati">github.com/robotane/rati</a>), the
 * in-house ranking engine published as a standalone tool and pinned here as the
 * {@code solvers/rati} git submodule. It consumes a KoAT-format integer transition system
 * (produced by {@link fr.univreunion.bcterm.its.KoatPrinter} from the path-length
 * ITS) and synthesises a lexicographic ranking function — lifting cTI's ranking
 * blind spots (bounded up-counters, multi-location cycles, region-split loops).
 *
 * <p>Invoked as an external process exactly like {@link IRankFinderProver}, so the
 * engine stays fully decoupled from the bytecode analyser (single source of truth
 * in the {@code solvers/rati} submodule, no duplicated ranking code). The KoAT file is self-contained
 * (its {@code (STARTTERM …)} fixes the entry), so to probe a method's acyclic-input
 * context specialisations the caller simply emits a separate KoAT file per context
 * (each starting at the {@code __nc…} location).
 *
 * <p>Apron (JNI) needs its native libraries on the path ({@code solvers/rati/lib}). A sound
 * over-approximation: only {@code TERMINATES} is trusted; {@code UNKNOWN} is
 * inconclusive.
 */
public final class RatiProver {

    private static final int TIMEOUT_SECONDS = 60;

    public String name() { return "RaTI"; }

    /** The RaTI jar ({@code solvers/rati/target/rati.jar}, overridable via {@code -Dbcterm.ratiJar}). */
    private static File jar() {
        String override = System.getProperty("bcterm.ratiJar");
        return new File(override != null ? override : "solvers/rati/target/rati.jar").getAbsoluteFile();
    }

    /** The Apron/GMP native-library directory ({@code solvers/rati/lib}, overridable via {@code -Dbcterm.ratiLib}). */
    private static File libDir() {
        String override = System.getProperty("bcterm.ratiLib");
        return new File(override != null ? override : "solvers/rati/lib").getAbsoluteFile();
    }

    /** True iff the RaTI jar has been built (submodule initialised + {@code mvn package}). */
    public static boolean isAvailable() { return jar().isFile(); }

    /**
     * Proves termination of the KoAT-format ITS in {@code koatFile} (from its
     * declared start functor).
     *
     * @return TERMINATES on exit 0; UNKNOWN on exit 1 (unproved) or timeout;
     *         NOT_AVAILABLE if the jar is missing; ERROR on infrastructure failure.
     */
    public TerminationResult prove(File koatFile) {
        File jar = jar(), lib = libDir();
        if (!jar.isFile()) return TerminationResult.NOT_AVAILABLE;
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        List<String> cmd = new ArrayList<String>();
        cmd.add(java);
        cmd.add("-Djava.library.path=" + lib.getAbsolutePath());
        cmd.add("--enable-native-access=ALL-UNNAMED");
        cmd.add("-jar");
        cmd.add(jar.getAbsolutePath());
        cmd.add(koatFile.getAbsolutePath());
        cmd.add("--quiet");
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.environment().merge("LD_LIBRARY_PATH", lib.getAbsolutePath(),
                    (old, add) -> add + File.pathSeparator + old);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                System.err.println("[RaTI] timeout after " + TIMEOUT_SECONDS + "s");
                return TerminationResult.UNKNOWN;
            }
            String out = new String(p.getInputStream().readAllBytes()).trim();
            switch (p.exitValue()) {
                case 0:  return TerminationResult.TERMINATES;
                case 1:  return TerminationResult.UNKNOWN;
                default:
                    System.err.println("[RaTI] error (exit " + p.exitValue() + "): " + out);
                    return TerminationResult.ERROR;
            }
        } catch (IOException | InterruptedException e) {
            System.err.println("[RaTI] error: " + e.getMessage());
            return TerminationResult.ERROR;
        }
    }
}
