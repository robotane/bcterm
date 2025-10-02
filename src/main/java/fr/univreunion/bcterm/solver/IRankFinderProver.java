package fr.univreunion.bcterm.solver;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Termination prover backed by iRankFinder (Doménech &amp; Genaim), run from the
 * {@code bcterm-irankfinder} Docker image (built from
 * {@code solvers/irankfinder.Dockerfile}). It consumes a KoAT-format integer
 * transition system (produced by {@link fr.univreunion.bcterm.its.KoatPrinter}
 * from the path-length ITS) and synthesises ranking functions — lifting cTI's
 * ranking blind spots (bounded up-counters, multi-location cycles).
 *
 * <p>Used as a portfolio fallback to {@link BinTermProver} (cTI): a sound
 * over-approximation, so only a {@code YES} verdict is trusted as TERMINATES;
 * {@code NO} (the ITS is non-terminating) does <em>not</em> imply the program is,
 * and {@code MAYBE} is inconclusive — both map to UNKNOWN.
 */
public final class IRankFinderProver {

    /** Docker image built by solvers/irankfinder.Dockerfile. */
    public static final String IMAGE = "bcterm-irankfinder";

    private static final int TIMEOUT_SECONDS = 120;

    public String name() { return "iRankFinder"; }

    /** True iff docker and the {@code bcterm-irankfinder} image are both present. */
    public static boolean isAvailable() {
        String docker = findDocker();
        try {
            Process p = new ProcessBuilder(docker, "image", "inspect", IMAGE)
                    .redirectErrorStream(true).start();
            if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroyForcibly(); return false; }
            return p.exitValue() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    /**
     * Proves termination of the KoAT-format ITS in {@code koatFile}.
     *
     * @return TERMINATES on {@code YES}; UNKNOWN on {@code NO}/{@code MAYBE}/timeout;
     *         NOT_AVAILABLE / ERROR on infrastructure failure.
     */
    public TerminationResult prove(File koatFile) {
        String docker = findDocker();
        File dir = koatFile.getAbsoluteFile().getParentFile();
        String name = koatFile.getName();
        try {
            ProcessBuilder pb = new ProcessBuilder(docker, "run", "--rm",
                    "-v", dir.getAbsolutePath() + ":/work",
                    IMAGE, "-f", "/work/" + name, "-t", "qnlrf_2", "-i", "polyhedra");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                System.err.println("[iRankFinder] timeout after " + TIMEOUT_SECONDS + "s");
                return TerminationResult.UNKNOWN;
            }
            String out = new String(p.getInputStream().readAllBytes());
            for (String line : out.split("\\R")) {
                String t = line.trim();
                if ("YES".equals(t)) return TerminationResult.TERMINATES;
                if ("NO".equals(t) || "MAYBE".equals(t)) return TerminationResult.UNKNOWN;
            }
            System.err.println("[iRankFinder] no verdict in output");
            return TerminationResult.UNKNOWN;
        } catch (IOException | InterruptedException e) {
            System.err.println("[iRankFinder] error: " + e.getMessage());
            return TerminationResult.ERROR;
        }
    }

    private static String findDocker() {
        for (String p : new String[]{"/usr/bin/docker", "/usr/local/bin/docker"}) {
            if (new File(p).canExecute()) return p;
        }
        return "docker";
    }
}
