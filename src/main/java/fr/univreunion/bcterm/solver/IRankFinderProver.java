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

    /**
     * Cross-check probe: asks iRankFinder to <em>prove the ITS non-terminating</em>
     * (its {@code -nt} recurrent-set / fixpoint engines, with reachability), rather
     * than to rank it. This is the contradiction channel for the soundness audit
     * ({@link fr.univreunion.bcterm.Main} {@code --cross-check}): if iRF proves the
     * very ITS that cTI claims TERMINATES is non-terminating, cTI is unsound on this
     * instance (both analyse the same path-length ITS, and iRF is sound on it).
     *
     * <p>Empirically this fires rarely on path-length ITSs (iRF's non-termination
     * engine is incomplete on the multi-location, non-deterministic systems the
     * abstraction produces — measured MAYBE even on the known-divergent CE 4.1).
     * It is wired so the alarm lights up automatically the day a non-termination
     * prover that <em>does</em> fire on these systems is plugged in. A sound
     * over-approximation in the safe direction: a false {@code NO} would only
     * decline a cТI proof (cost precision), never accept a wrong one.
     *
     * @return {@code true} iff iRF emits {@code NO} (ITS proven non-terminating);
     *         {@code false} on {@code YES}/{@code MAYBE}/timeout/any failure.
     */
    public boolean provesNonTermination(File koatFile) {
        String docker = findDocker();
        File dir = koatFile.getAbsoluteFile().getParentFile();
        String name = koatFile.getName();
        try {
            ProcessBuilder pb = new ProcessBuilder(docker, "run", "--rm",
                    "-v", dir.getAbsolutePath() + ":/work",
                    IMAGE, "-f", "/work/" + name,
                    "-nt", "monotonicrecset", "fixpoint", "-nt-reach", "-i", "polyhedra");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return false;
            }
            String out = new String(p.getInputStream().readAllBytes());
            for (String line : out.split("\\R")) {
                if ("NO".equals(line.trim())) return true;
            }
            return false;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    private static String findDocker() {
        for (String p : new String[]{"/usr/bin/docker", "/usr/local/bin/docker"}) {
            if (new File(p).canExecute()) return p;
        }
        return "docker";
    }
}
