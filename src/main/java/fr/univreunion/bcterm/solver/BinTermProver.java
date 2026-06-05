package fr.univreunion.bcterm.solver;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Termination prover backed by cTI (Mesnard &amp; Payet, Université de La Réunion).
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

    /**
     * Opt-in gate for the cTI-backed test cases. cTI is no longer the production
     * prover (the default backend is RaTI) — it survives as the paper-faithful
     * affine prover and the independent {@code --cross-check} oracle. Its tests
     * (driven by {@link #findCtiSrc}, e.g. the ~500&nbsp;s {@code TerminationCasesTest})
     * dominate the suite, so they are SKIPPED by default and run only when opted in
     * with {@code -Pcti} (which sets {@code -Dcti.tests=true}). Still requires the
     * cTI source to be present.
     */
    public static boolean ctiTestsEnabled() {
        return Boolean.getBoolean("cti.tests") && findCtiSrc() != null;
    }

    private TerminationResult runCti(String swipl, File ctiSrc, File plFile, String mainPredicate) {
        String absPath = escape(plFile.getAbsolutePath());
        // Run from cTI src/ so use_module(main) resolves to src/main.pl.
        // Verdict: TERMINATES iff cTI's term-condition Cond for the predicate is
        // not the integer 0 (Cond=0 = "cannot prove termination" / potential
        // divergence; a non-zero Cond is the proven termination condition).
        //
        // IMPORTANT — match the EXACT arity of the source predicate. cTI also
        // emits internal binary-unfolding predicates that REUSE the name with a
        // doubled arity (e.g. m_walk/2) whose Cond can be 1 even when the real
        // source predicate m_walk/1 has Cond=0. An arity-agnostic functor(H,N,_)
        // match would pick the internal one and wrongly report TERMINATES for a
        // non-terminating method (e.g. walk on a possibly-cyclic list). We
        // therefore match functor(H, N, A) with A read from the
        // emitted .pl clause head.
        int arity = arityOf(plFile, mainPredicate);
        String functorArity = arity >= 0 ? Integer.toString(arity) : "_";
        String goal = String.format(
            "use_module(main), " +
            "file_termconds('%s', TCs), " +
            "(member(predicate_term_condition(H,Cond), TCs), functor(H,'%s',%s), " +
            "Cond \\== 0 " +
            "-> write(terminates) ; write(unknown)), nl, halt.",
            absPath, mainPredicate, functorArity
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

    /**
     * Arity of {@code predicate} as declared in {@code plFile}: scans for a clause
     * head {@code predicate(arg, …)} and counts the top-level arguments. Returns
     * {@code -1} if no head is found (caller falls back to an arity-agnostic match).
     * Matches the exact name (so {@code m_walk} does not match {@code m_walk__nc_l0}).
     */
    static int arityOf(File plFile, String predicate) {
        try {
            for (String line : new String(java.nio.file.Files.readAllBytes(plFile.toPath())).split("\\R")) {
                String s = line.trim();
                if (!s.startsWith(predicate)) continue;
                int open = predicate.length();
                if (open >= s.length() || s.charAt(open) != '(') continue;   // name must be followed by '('
                int close = s.indexOf(')', open);
                if (close < 0) continue;
                String args = s.substring(open + 1, close).trim();
                if (args.isEmpty()) return 0;
                int depth = 0, count = 1;
                for (int i = 0; i < args.length(); i++) {
                    char c = args.charAt(i);
                    if (c == '(' || c == '[') depth++;
                    else if (c == ')' || c == ']') depth--;
                    else if (c == ',' && depth == 0) count++;
                }
                return count;
            }
        } catch (IOException e) {
            // -1 degrades to the arity-agnostic match; still surface the read
            // failure so a missing/unreadable .pl file is diagnosable.
            System.err.println("[cTI] could not read " + plFile + " for arity scan — " + e.getMessage());
        }
        return -1;
    }

    private static String escape(String path) {
        return path.replace("\\", "\\\\").replace("'", "\\'");
    }
}
