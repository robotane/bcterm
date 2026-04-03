package fr.univreunion.bcterm.solver;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Complexity-bounds backend backed by KoAT2 (Aprove group, RWTH Aachen). KoAT2
 * computes a worst-case runtime (and size) complexity bound for an integer
 * transition system — the capability cTI and iRankFinder do not provide.
 *
 * <p>It consumes the same KoAT-format ITS that {@link IRankFinderProver} does
 * (produced by {@link fr.univreunion.bcterm.its.KoatPrinter}), so one ITS export
 * drives termination (cTI / iRankFinder) and complexity (KoAT) alike.
 *
 * <p>Runtime is the statically-linked {@code koat2} binary at
 * {@code solvers/koat/koat2} (fetched by {@code solvers/koat/fetch.sh}), or the
 * path in the {@code KOAT2} environment variable. KoAT prints a line like
 * {@code 2*Arg_0+1 {O(n)}}; we parse the bound and its big-O class.
 */
public final class KoatProver {

    private static final int TIMEOUT_SECONDS = 120;
    // e.g. "2*Arg_0*Arg_1+5*Arg_0+3 {O(n^2)}"  or  "inf {Infinity}"
    private static final Pattern BOUND = Pattern.compile("^(.*?)\\s*\\{(.+?)\\}\\s*$");

    public String name() { return "KoAT2"; }

    /** Path to the koat2 binary, or {@code null} if not installed. */
    public static File findKoat() {
        String env = System.getenv("KOAT2");
        if (env != null) {
            File f = new File(env);
            if (f.canExecute()) return f.getAbsoluteFile();
        }
        File f = new File("solvers/koat/koat2");
        return f.canExecute() ? f.getAbsoluteFile() : null;
    }

    public static boolean isAvailable() { return findKoat() != null; }

    /**
     * Computes the worst-case runtime complexity of the KoAT-format ITS in
     * {@code koatFile}.
     *
     * @return a finite bound, {@link ComplexityResult#INFINITE} when KoAT reports
     *         {@code inf}, or {@link ComplexityResult#UNAVAILABLE} on failure.
     */
    public ComplexityResult analyse(File koatFile) {
        return analyse(koatFile, false);
    }

    /**
     * As {@link #analyse(File)}, but optionally enabling KoAT's partial-evaluation
     * control-flow refinement ({@code --cfr pe}). CFR propagates an entry guard into a
     * loop as an invariant — exactly what a closed-world numeric precondition needs: a
     * {@code while(n!=0)n--} restricted to {@code n >= 0} at entry is unbounded without it
     * (the abstract {@code n <= -1} sign-split branch looks divergent) and {@code O(1)} with
     * it. CFR is costlier, so it is reserved for the Plan A closed-world tier and never used
     * on the default bound path.
     */
    public ComplexityResult analyse(File koatFile, boolean cfr) {
        File koat = findKoat();
        if (koat == null) {
            System.err.println("[KoAT] koat2 not found. Run: solvers/koat/fetch.sh "
                    + "(or set KOAT2=/path/to/koat2)");
            return ComplexityResult.UNAVAILABLE;
        }
        try {
            ProcessBuilder pb = cfr
                    ? new ProcessBuilder(koat.getAbsolutePath(),
                            "analyse", "--cfr", "pe", "-i", koatFile.getAbsolutePath())
                    : new ProcessBuilder(koat.getAbsolutePath(),
                            "analyse", "-i", koatFile.getAbsolutePath());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                System.err.println("[KoAT] timeout after " + TIMEOUT_SECONDS + "s");
                return ComplexityResult.UNAVAILABLE;
            }
            String out = new String(p.getInputStream().readAllBytes());
            // KoAT2's --cfr partial-evaluation can abort with an OCaml exception instead of a
            // verdict — notably `Z.of_substring_base: invalid digit` raised in
            // ApronInterface.interval_from_apron when the property-based abstraction meets an
            // UNBOUNDED Apron interval (an input domain positive but unbounded above, e.g.
            // subtractive gcd for a>=1,b>=1). That is an upstream crash, not "no bound": surface
            // it once, concisely, and degrade to UNAVAILABLE so the caller falls back cleanly
            // (the closed-world tier then tries RaTI) rather than silently reading an empty parse.
            if (crashed(p.exitValue(), out)) {
                System.err.println("[KoAT] aborted (exit " + p.exitValue() + ", "
                        + crashSummary(out) + ") — treating as no bound");
                return ComplexityResult.UNAVAILABLE;
            }
            return parse(out);
        } catch (IOException | InterruptedException e) {
            System.err.println("[KoAT] error: " + e.getMessage());
            return ComplexityResult.UNAVAILABLE;
        }
    }

    /** Whether KoAT terminated abnormally: a non-zero exit whose output carries no bound line
     *  but an OCaml runtime-error banner (so a clean {@code inf {Infinity}} on exit 0 is NOT a
     *  crash). Conservative — only the unmistakable "internal error / uncaught exception" shape
     *  counts, leaving ordinary parse failures to {@link #parse}. */
    static boolean crashed(int exit, String output) {
        if (exit == 0) return false;
        return output.contains("uncaught exception")
                || output.contains("internal error")
                || output.contains("Fatal error");
    }

    /** A one-line gist of a crash banner — the first exception line, trimmed — for the log. */
    static String crashSummary(String output) {
        for (String line : output.split("\\R")) {
            String t = line.trim();
            if (t.contains("exception") || t.contains("Fatal error") || t.contains("Raised")) {
                return t.length() > 120 ? t.substring(0, 120) + "…" : t;
            }
        }
        return "no diagnostic";
    }

    /** Extracts the last {@code <bound> {O(...)}} line from KoAT's output. */
    static ComplexityResult parse(String output) {
        ComplexityResult last = ComplexityResult.UNAVAILABLE;
        for (String line : output.split("\\R")) {
            Matcher m = BOUND.matcher(line.trim());
            if (!m.matches()) continue;
            String bound = m.group(1).trim();
            String bigO = m.group(2).trim();
            last = ("inf".equalsIgnoreCase(bound) || "Infinity".equalsIgnoreCase(bigO))
                    ? ComplexityResult.INFINITE
                    : ComplexityResult.of(bound, bigO);
        }
        return last;
    }
}
