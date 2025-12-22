package fr.univreunion.bcterm.solver;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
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
        return override != null ? new File(override).getAbsoluteFile()
                                : locate("solvers/rati/target/rati.jar");
    }

    /** The Apron/GMP native-library directory ({@code solvers/rati/lib}, overridable via {@code -Dbcterm.ratiLib}). */
    private static File libDir() {
        String override = System.getProperty("bcterm.ratiLib");
        return override != null ? new File(override).getAbsoluteFile()
                                : locate("solvers/rati/lib");
    }

    /**
     * Resolves a repo-relative path first against the working directory, then by
     * walking up the directory tree of the running code (the BCTerm jar or
     * {@code target/classes}). Without this the relative default only resolved
     * when launched from the repo root, so RaTI was silently {@code NOT_AVAILABLE}
     * anywhere else. Falls back to the CWD-relative path (the documented
     * NOT_AVAILABLE contract) when nothing matches.
     */
    private static File locate(String relative) {
        File cwd = new File(relative).getAbsoluteFile();
        if (cwd.exists()) return cwd;
        for (File d = codeBaseDir(); d != null; d = d.getParentFile()) {
            File cand = new File(d, relative);
            if (cand.exists()) return cand;
        }
        return cwd;
    }

    /** Directory holding the running code: the jar's dir, or the classes dir itself. */
    private static File codeBaseDir() {
        try {
            File loc = new File(RatiProver.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            return loc.isFile() ? loc.getParentFile() : loc;
        } catch (Exception e) {
            return new File(".").getAbsoluteFile();
        }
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
            // Drain stdout CONCURRENTLY: reading only after waitFor() deadlocks if
            // the child fills the ~64KB pipe buffer (it blocks writing, never exits,
            // we never read). Today --quiet keeps output tiny so it was masked.
            final InputStream is = p.getInputStream();
            final ByteArrayOutputStream buf = new ByteArrayOutputStream();
            Thread drainer = new Thread(() -> {
                try { is.transferTo(buf); } catch (IOException ignored) { /* closed on destroy */ }
            }, "rati-stdout");
            drainer.setDaemon(true);
            drainer.start();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                System.err.println("[RaTI] timeout after " + TIMEOUT_SECONDS + "s");
                return TerminationResult.UNKNOWN;
            }
            drainer.join(1000);
            String out;
            synchronized (buf) { out = buf.toString(StandardCharsets.UTF_8).trim(); }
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
