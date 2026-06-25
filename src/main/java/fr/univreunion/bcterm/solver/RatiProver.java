package fr.univreunion.bcterm.solver;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.KoatPrinter;

/**
 * Termination prover backed by <b>RaTI</b> (Ranking-based Termination Inference,
 * <a href="https://github.com/robotane/rati">github.com/robotane/rati</a>), the
 * in-house ranking engine published as a standalone tool and pinned here as the
 * {@code solvers/rati} git submodule. It consumes a KoAT-format integer transition system
 * (produced by {@link fr.univreunion.bcterm.its.KoatPrinter} from the path-length
 * ITS) and synthesises a lexicographic ranking function — covering bounded
 * up-counters, multi-location cycles and region-split loops.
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

    // Per-invocation CPU-time budget (RLIMIT_CPU, seconds of CPU summed over the
    // child's threads — NOT wall-clock). Default 30, override with
    // -Dbcterm.ratiTimeout=N.
    //
    // Why a CPU cap, not a wall cap: a wall cap makes the verdict depend on machine
    // load. A legitimate proof that needs ~15 CPU-seconds (BubbleSort.sort is the
    // corpus's hardest at 14.96s) finishes in ~15s wall on an idle box but in 30s+
    // wall on a saturated one — so the old 15s WALL cap turned its TERMINATES into a
    // spurious UNKNOWN purely under contention (and a corpus measurement showed
    // several legitimate proofs live in the 5–15s band, all at risk). Capping CPU
    // time instead is load-invariant: the child is charged only for work it actually
    // does, so the same input yields the same verdict whether the box is idle or
    // oversubscribed. The child runs with -XX:ActiveProcessorCount=1 +UseSerialGC so
    // its charged CPU ≈ the solver's real work (not parallel GC/JIT noise on other
    // threads — the gotcha that broke an earlier prototype).
    //
    // Why 30: a corpus probe (Julia09, 87 RaTI calls on an idle box) put the hardest
    // LEGITIMATE proof at ~15 CPU-s with a sharp cliff below; 30 gives 2x headroom
    // over it while still bounding a genuinely divergent LP solve. The per-method
    // budget (-Dbcterm.methodBudget, Main's cascade) remains the aggregate guard. A
    // capped proof is sound (UNKNOWN). Read live (not cached at class-load) so a
    // caller — or a capability test — can widen it via System.setProperty before an
    // analysis without depending on class-init order.
    private static int timeoutSeconds() {
        try {
            int v = Integer.parseInt(System.getProperty("bcterm.ratiTimeout", "30"));
            return v > 0 ? v : 30;
        } catch (NumberFormatException e) {
            return 30;
        }
    }

    // Wall-clock SAFETY backstop (seconds): kills a child that hangs WITHOUT burning
    // CPU (blocked on I/O, a D-state, a stuck pipe) — cases the CPU cap can never
    // reach. Generous on purpose so it never fires before the CPU cap on a merely
    // loaded box (a cpuCap-CPU-second proof under Nx oversubscription takes ~N*cpuCap
    // wall): default = 6x the CPU cap, override with -Dbcterm.ratiWallCap=N.
    private static int wallBackstopSeconds(int cpuCap) {
        try {
            int v = Integer.parseInt(System.getProperty("bcterm.ratiWallCap",
                    Integer.toString(cpuCap * 6)));
            return v > 0 ? v : cpuCap * 6;
        } catch (NumberFormatException e) {
            return cpuCap * 6;
        }
    }

    // ---- Verdict memoization -------------------------------------------------
    // RaTI is a pure function of its KoAT input: identical bytes ⇒ identical
    // verdict. Every analysis tier (ranking, acyclic-context, guaranteed-context,
    // divergent-drop) and the cross-check re-emit the same method's ITS and would
    // otherwise each re-spawn a full JVM (+ JIT warm-up + Apron native load) to
    // recompute it — and prove()/provesNonTermination() run the *identical*
    // command, differing only in how they read the exit code. So we cache the raw
    // exit code keyed on the KoAT file's content hash (not its path: callers reuse
    // temp-file paths), and both entry points derive their verdict from it. Caching
    // a timeout is sound and the biggest single win — a budget-capped nested-loop
    // method is paid once, not on each of its 2–4 re-proofs. Disable with
    // -Dbcterm.ratiCache=false.
    private static final boolean CACHE_ENABLED =
            !"false".equalsIgnoreCase(System.getProperty("bcterm.ratiCache", "true"));
    // Unbounded on purpose: in a one-shot CLI run the number of distinct keys is
    // capped by the program's method count (each method's ITS hashes to one entry,
    // re-proved a handful of times across tiers), so the map is small and lives for
    // the process. It would need an LRU bound only if RatiProver were ever reused
    // across many programs inside a long-lived JVM (e.g. a server or batch driver).
    private static final Map<String, Integer> EXIT_CACHE = new ConcurrentHashMap<>();
    // One-shot marker (under -Dbcterm.ratiDebug) confirming the in-process path engaged.
    private static final java.util.concurrent.atomic.AtomicBoolean IN_PROC_SEEN =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final int RC_TIMEOUT = -1;   // process killed at the cap (→ UNKNOWN / not NT)
    private static final int RC_ERROR   = -2;   // infrastructure failure (never cached)

    // Bottom-up summary cut (-Dbcterm.bottomUpSummary): the entry functors of callees
    // already proved UNCONDITIONALLY terminating, whose bodies the in-process bridge may
    // exclude from this method's reachable ITS (see RatiItsBridge#toRati). Set per method
    // by Main's bottom-up verdict loop before each prove; empty = no cut (byte-identical).
    // The verdict loop is sequential over methods (only a single method's ranking tiers run
    // in parallel, all sharing this same cut), so a volatile field is race-free here.
    private volatile java.util.Set<String> cutEntries = java.util.Collections.emptySet();

    // In-process twin of EXIT_CACHE. The forked path never re-proved a duplicate entry —
    // tier 3 re-enumerating the guaranteed entry, the portfolio's re-probes — because the
    // identical KoAT bytes hit the content-hash cache. The object-handoff path skipped the
    // serialisation and with it the cache, so every duplicate paid a full bridge translation
    // + engine run again. Within one run the whole-program ITS object is immutable and the
    // engine deterministic, so the exit code is a pure function of (ITS identity, entry,
    // bottom-up cut): memoizing on that triple restores the fork path's dedup exactly.
    // Keyed on the ITS OBJECT (no equals/hashCode override ⇒ reference identity in the
    // outer map — collision-free, unlike identityHashCode). Shares -Dbcterm.ratiCache.
    private final Map<IntegerTransitionSystem, Map<String, Integer>> IN_PROC_CACHE =
            new ConcurrentHashMap<>();
    private volatile String cutDigest = "";

    /** Sets the bottom-up summary cut for the next method's proofs (null = none). */
    public void setCutEntries(java.util.Set<String> c) {
        this.cutEntries = (c == null) ? java.util.Collections.<String>emptySet() : c;
        this.cutDigest = cutDigest(this.cutEntries);
    }

    /** SHA-256 over the sorted cut entries — a compact, collision-safe key component
     *  recomputed once per method (not per proof; the cut can reach hundreds of entries). */
    private static String cutDigest(java.util.Set<String> cut) {
        if (cut.isEmpty()) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (String e : new java.util.TreeSet<String>(cut)) {
                md.update(e.getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            return null;   // no SHA-256 → skip the memo for this cut, never wrong
        }
    }

    // -Dbcterm.proofSplit: split the per-method in-process proof wall into the bcterm→rati
    // bridge (toRati: ITS translation + reachable BFS) vs the rati engine (proveExitCode:
    // invariants + ranking tiers). Locates the ~253s that tier timing leaves unaccounted.
    private static final boolean PROOF_SPLIT = Boolean.getBoolean("bcterm.proofSplit");
    private static final java.util.concurrent.atomic.AtomicLong BRIDGE_NS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong ENGINE_NS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong PROOF_N =
            new java.util.concurrent.atomic.AtomicLong();
    static {
        if (PROOF_SPLIT) Runtime.getRuntime().addShutdownHook(new Thread(() ->
                System.err.println(String.format(
                        "[proofSplit] bridge(toRati)=%.1fs engine(proveExitCode)=%.1fs n=%d",
                        BRIDGE_NS.get() / 1e9, ENGINE_NS.get() / 1e9, PROOF_N.get()))));
    }

    public String name() { return "RaTI"; }

    /** The RaTI jar ({@code solvers/rati/target/rati.jar}, overridable via {@code -Dbcterm.ratiJar}). */
    static File jar() {
        String override = System.getProperty("bcterm.ratiJar");
        return override != null ? new File(override).getAbsoluteFile()
                                : locate("solvers/rati/target/rati.jar");
    }

    /** The Apron/GMP native-library directory ({@code solvers/rati/lib}, overridable via {@code -Dbcterm.ratiLib}). */
    static File libDir() {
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
    static File locate(String relative) {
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
        return prove(koatFile, 0);
    }

    /**
     * As {@link #prove(File)}, but caps this individual call at
     * {@code min(capSeconds, ratiTimeout)} when {@code capSeconds > 0} — the building
     * block for an aggregate per-method wall-clock budget (Main's cascade), so the
     * three ranking tiers and the acyclic tier's inner loop share one bound instead of
     * each getting the full {@code ratiTimeout}. {@code capSeconds <= 0} keeps the
     * default budget (today's behaviour). A timeout incurred UNDER a reduced cap is NOT
     * memoized: a later call with more remaining budget might still prove the same ITS,
     * so caching the budget-limited UNKNOWN would be unsound. Definitive verdicts
     * (exit 0/1/3) and full-budget timeouts remain cached as before.
     */
    public TerminationResult prove(File koatFile, int capSeconds) {
        if (!jar().isFile()) return TerminationResult.NOT_AVAILABLE;
        // Race the §8 stack-projection cap ahead of the exact run as a short probe: it
        // is sub-second when it succeeds, so a projected TERMINATES is a fast, sound win
        // (e.g. SolveDP 9.4s->0.5s, BubbleSort.sort timeout->0.5s). Anything less than
        // TERMINATES (UNKNOWN, a downgraded spurious non-termination, or a probe-cap
        // timeout) falls through to the exact run, which keeps every proof projection
        // would lose (a stack-carried iterator/sign-split decrease). The probe never
        // returns a non-TERMINATES verdict of its own — it can only shortcut a win.
        if (projectRace()) {
            int probe = projectProbeSeconds();
            int probeCap = capSeconds > 0 ? Math.min(capSeconds, probe) : probe;
            if (runRati(koatFile, probeCap, true) == 0) return TerminationResult.TERMINATES;
        }
        switch (runRati(koatFile, capSeconds, false)) {
            case 0:  return TerminationResult.TERMINATES;
            case 1:  return TerminationResult.UNKNOWN;
            // 3 = NONTERMINATES of the ITS. The path-length front-end
            // over-approximates the program, so a non-terminating ITS does NOT
            // imply the program diverges (the divergent run may be spurious): it
            // is not a TERMINATES, and we must not propagate non-termination —
            // so it maps to UNKNOWN here, not a verdict. (The cross-check reads
            // this signal separately via provesNonTermination, where ITS-level
            // non-termination is exactly what it wants.)
            case 3:          return TerminationResult.UNKNOWN;
            case RC_TIMEOUT: return TerminationResult.UNKNOWN;
            default:         return TerminationResult.ERROR;   // RC_ERROR / unexpected exit
        }
    }

    /**
     * Object-handoff prove: ranks the method reachable from {@code entry} in the
     * BCTerm ITS {@code bcIts} <em>without serialising it to KoAT text or forking a
     * JVM</em>. It translates the system to RaTI's ITS model ({@link RatiItsBridge})
     * and calls {@link fr.univreunion.rati.rank.RankMain#proveExitCode(
     * fr.univreunion.rati.its.IntegerTransitionSystem, String)} in this JVM — warm
     * JIT, Apron loaded once — which is the dominant per-method cost the old fork paid
     * on every one of the hundreds of methods.
     *
     * <p>Verdict-neutral by construction: the in-process call runs the identical
     * {@code RankMain} cascade the forked CLI runs, on an ITS built to be the exact
     * object {@code KoatParser.parse(KoatPrinter.print(bcIts, entry))} yields (see
     * {@link RatiItsBridge}). Any infrastructure failure (rati/Apron not loadable, an
     * unexpected throw) falls back to forking the KoAT file, so a verdict is never lost
     * to an in-process glitch.
     *
     * <p>Bounding shifts from the fork's {@code RLIMIT_CPU} (which cannot apply to a
     * thread) to RaTI's deterministic internal work budgets. The §8 stack-projection
     * race ({@link #projectRace()}) is a fork-only booster and is bypassed here; a run
     * that wants it sets {@code -Dbcterm.ratiInProcess=false} to take the forked path.
     *
     * @param bcIts the whole-program BCTerm ITS (the analyser already holds it)
     * @param entry the method's start functor in {@code bcIts}
     * @param capSeconds per-call CPU cap for the fork fallback ({@code <=0} = default)
     */
    public TerminationResult prove(IntegerTransitionSystem bcIts, String entry, int capSeconds) {
        if (bcIts == null || entry == null) return TerminationResult.UNKNOWN;
        if (inProcess()) {
            // Memo lookup BEFORE the bridge: a duplicate prove (same ITS object, same
            // entry functor, same cut) skips the translation too, not just the engine.
            String digest = cutDigest;
            Map<String, Integer> memo = CACHE_ENABLED && digest != null
                    ? IN_PROC_CACHE.computeIfAbsent(bcIts, k -> new ConcurrentHashMap<>())
                    : null;
            String key = entry + " " + digest;
            Integer rc = memo != null ? memo.get(key) : null;
            if (rc == null) {
                rc = tryInProcess(bcIts, entry);
                if (rc != null && memo != null) memo.put(key, rc);
            }
            if (rc != null) return mapVerdict(rc);
            // fall through to the fork (an infrastructure failure, not a verdict)
        }
        if (!jar().isFile()) return TerminationResult.NOT_AVAILABLE;
        try {
            File koat = File.createTempFile("bcterm-rati-", ".koat");
            Files.write(koat.toPath(),
                    KoatPrinter.print(bcIts, entry).getBytes(StandardCharsets.UTF_8));
            TerminationResult r = prove(koat, capSeconds);
            koat.delete();
            return r;
        } catch (IOException e) {
            return TerminationResult.ERROR;
        }
    }

    /**
     * Runs RaTI in this JVM on the object-translated ITS, returning its raw exit code,
     * or {@code null} on an infrastructure fault so the caller forks instead.
     * {@code RankMain.proveExitCode} is written to never throw (it maps Apron/prover
     * failures to exit codes), so a throw — or a missing rati/Apron class at runtime —
     * is a genuine infrastructure fault, not an analysis outcome.
     */
    private Integer tryInProcess(IntegerTransitionSystem bcIts, String entry) {
        try {
            if (PROOF_SPLIT) {
                long t0 = System.nanoTime();
                fr.univreunion.rati.its.IntegerTransitionSystem rIts =
                        RatiItsBridge.toRati(bcIts, entry, cutEntries);
                long t1 = System.nanoTime();
                Integer rc = fr.univreunion.rati.rank.RankMain.proveExitCode(rIts, RatiItsBridge.INIT);
                long t2 = System.nanoTime();
                BRIDGE_NS.addAndGet(t1 - t0);
                ENGINE_NS.addAndGet(t2 - t1);
                PROOF_N.incrementAndGet();
                return rc;
            }
            fr.univreunion.rati.its.IntegerTransitionSystem rIts =
                    RatiItsBridge.toRati(bcIts, entry, cutEntries);
            if (Boolean.getBoolean("bcterm.ratiDebug") && IN_PROC_SEEN.compareAndSet(false, true))
                System.err.println("[RaTI] in-process object handoff ENGAGED");
            maybeDumpEngineInput(rIts, entry);
            Integer __rc = fr.univreunion.rati.rank.RankMain.proveExitCode(rIts, RatiItsBridge.INIT);
            maybeDumpEngineVerdict(entry, __rc);
            return __rc;
        } catch (LinkageError e) {
            return null;   // rati/Apron not loadable in-process → fork
        } catch (RuntimeException e) {
            return null;   // unexpected throw → fork (sound: never a wrong verdict)
        }
    }

    // TEMP diagnostic (-Dbcterm.dumpRatiDir=<dir> -Dbcterm.dumpRatiEntry=<substr,...>):
    // writes the EXACT engine input (rati ITS after the bottom-up cut, KoAT text) and the
    // raw exit code for every in-process prove whose entry functor matches a substring.
    private static final String DUMP_DIR = System.getProperty("bcterm.dumpRatiDir");
    private static final String[] DUMP_MATCH;
    static {
        String m = System.getProperty("bcterm.dumpRatiEntry", "");
        DUMP_MATCH = m.isEmpty() ? new String[0] : m.split(",");
    }
    private static final java.util.concurrent.atomic.AtomicInteger DUMP_N =
            new java.util.concurrent.atomic.AtomicInteger();
    private static boolean dumpMatches(String entry) {
        if (DUMP_DIR == null) return false;
        for (String s : DUMP_MATCH) if (entry.contains(s)) return true;
        return false;
    }
    private static void maybeDumpEngineInput(
            fr.univreunion.rati.its.IntegerTransitionSystem rIts, String entry) {
        if (!dumpMatches(entry)) return;
        try {
            String name = String.format("%03d_%s.koat", DUMP_N.incrementAndGet(),
                    entry.replaceAll("[^A-Za-z0-9_.]", "-"));
            Files.write(new File(DUMP_DIR, name).toPath(),
                    fr.univreunion.rati.its.KoatPrinter.print(rIts)
                            .getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            System.err.println("[dumpRati] cannot write: " + e.getMessage());
        }
    }
    private static void maybeDumpEngineVerdict(String entry, Integer rc) {
        if (!dumpMatches(entry)) return;
        System.err.println("[dumpRati] rc=" + rc + " entry=" + entry);
    }

    /** Maps a raw RaTI exit code to a verdict (see {@link #prove(File, int)}'s switch). */
    private static TerminationResult mapVerdict(int rc) {
        switch (rc) {
            case 0:          return TerminationResult.TERMINATES;
            case 1:          return TerminationResult.UNKNOWN;
            // 3 = NONTERMINATES of the ITS: the path-length front-end over-approximates,
            // so a non-terminating ITS does not imply the program diverges → UNKNOWN.
            case 3:          return TerminationResult.UNKNOWN;
            case RC_TIMEOUT: return TerminationResult.UNKNOWN;
            default:         return TerminationResult.ERROR;
        }
    }

    /**
     * Whether RaTI runs <em>in this JVM</em> (default) on a typed ITS object rather than
     * as a forked process per method. In-process removes the dominant per-call overhead
     * (cold JIT + a fresh Apron native load on every one of the hundreds of methods) and
     * the KoAT text serialise/parse round-trip, and is verdict-identical to the fork (same
     * {@code RankMain} cascade, an ITS object built to equal the parsed one). Kill-switch
     * {@code -Dbcterm.ratiInProcess=false} restores forking (also the automatic fallback
     * if the in-process engine cannot run).
     */
    private static boolean inProcess() {
        return !"false".equalsIgnoreCase(System.getProperty("bcterm.ratiInProcess", "true"));
    }

    /**
     * Runs RaTI on {@code koatFile} and returns its raw exit code (or {@link
     * #RC_TIMEOUT}/{@link #RC_ERROR}), memoized on the file's content hash so the
     * same ITS is never re-proved by a second JVM. Identical bytes ⇒ identical
     * verdict, so the cached code is exactly what a fresh spawn would yield.
     * Infrastructure failures ({@link #RC_ERROR}) and un-hashable inputs bypass the
     * cache and always re-run.
     */
    private int runRati(File koatFile, int capSeconds, boolean project) {
        int dflt = timeoutSeconds();
        int budget = (capSeconds > 0) ? Math.min(capSeconds, dflt) : dflt;
        // A timeout reached under a reduced cap is budget-limited, not definitive — a
        // later call with more remaining budget may prove the same ITS, so it must not
        // be cached. Only a full-budget timeout (or a real verdict) is cacheable.
        boolean cacheTimeout = budget >= dflt;
        // The projected and unprojected runs are different analyses of the same ITS and
        // can yield different exit codes, so they must not share a cache slot.
        String base = CACHE_ENABLED ? contentKey(koatFile) : null;
        // The cached verdict is a function of (ITS bytes, solver): stamping the RaTI
        // jar into the key keeps a jar rebuilt under a running process from serving
        // stale exit codes.
        String key = base == null ? null : (project ? "P:" : "U:") + jarStamp() + ":" + base;
        if (key != null) {
            Integer hit = EXIT_CACHE.get(key);
            if (hit != null) return hit;
        }
        int rc = spawn(koatFile, budget, project);
        boolean cacheable = rc != RC_ERROR && (rc != RC_TIMEOUT || cacheTimeout);
        if (key != null && cacheable) EXIT_CACHE.put(key, rc);
        return rc;
    }

    /**
     * Whether a termination proof <em>also</em> races a §8 stack-projection run against
     * the exact one. The cap composes a method's basic-block graph and projects the
     * operand stack out of the state, sidestepping the bignum blow-up that made a few
     * systems grind for tens of seconds. It is a sound over-approximation (never invents
     * a TERMINATES) but can lose precision (a stack-carried decrease — e.g. a JDK
     * iterator summary or a sign-split |x| — becomes UNKNOWN), so it must never
     * <em>replace</em> the exact run, only race alongside it: the first TERMINATES wins,
     * preserving every exact proof while capturing the projected speed-up and the few
     * proofs only projection finds. Default on; disable with
     * {@code -Dbcterm.ratiProjectRace=false}.
     */
    private static boolean projectRace() {
        return Boolean.parseBoolean(System.getProperty("bcterm.ratiProjectRace", "true"));
    }

    /**
     * CPU-second cap of the projected probe (default 8). Projection is fast by design —
     * a proof it can find lands well under a second — so a small cap captures its wins
     * while bounding the overhead it adds to methods only the exact run can prove.
     * Override with {@code -Dbcterm.ratiProjectProbeSeconds}.
     */
    private static int projectProbeSeconds() {
        try { return Math.max(1, Integer.getInteger("bcterm.ratiProjectProbeSeconds", 8)); }
        catch (RuntimeException e) {
            if (Boolean.getBoolean("bcterm.ratiDebug")) {
                System.err.println("[RaTI] ratiProjectProbeSeconds unreadable (" + e + "); using 8");
            }
            return 8;
        }
    }

    /** Identity stamp of the RaTI jar backing the cached exit codes. */
    private static String jarStamp() {
        File jar = jar();
        return jar.lastModified() + "-" + jar.length();
    }

    /** SHA-256 of the KoAT file's bytes (hex), or {@code null} if it cannot be read. */
    private static String contentKey(File koatFile) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(Files.readAllBytes(koatFile.toPath())));
        } catch (Exception e) {
            return null;   // unreadable / no SHA-256 → run uncached, never wrong
        }
    }

    /**
     * Spawns one RaTI process under a CPU-time limit; returns its exit code, {@link
     * #RC_TIMEOUT}, or {@link #RC_ERROR}. The child is launched through {@code sh -c
     * 'ulimit -t <cpuCap>; exec "$@"'} so RLIMIT_CPU bounds the seconds of CPU it may
     * burn (load-invariant), and runs with {@code -XX:ActiveProcessorCount=1
     * +UseSerialGC} so that charged CPU tracks the solver's real work rather than
     * parallel GC/JIT threads. A wall-clock {@code waitFor} is kept only as a backstop
     * for a child that hangs without consuming CPU.
     */
    private int spawn(File koatFile, int budgetSeconds, boolean project) {
        File jar = jar(), lib = libDir();
        if (!jar.isFile()) return RC_ERROR;
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        int cpuCap = budgetSeconds;
        int wallCap = wallBackstopSeconds(cpuCap);
        // Java argv ($1.. under the sh wrapper).
        List<String> jcmd = new ArrayList<String>();
        jcmd.add(java);
        jcmd.add("-XX:ActiveProcessorCount=1");
        jcmd.add("-XX:+UseSerialGC");
        // Forward any -Drati.* LP-tuning knob (pricing, exactArith, …) to the child:
        // RaTI reads them via System.getProperty in its own JVM, so without this they
        // never reach it. Lets a bcterm run select the solver's pivot/arith strategy.
        // rati.projectStack is managed per call (see below), not forwarded blindly.
        for (String k : System.getProperties().stringPropertyNames())
            if (k.startsWith("rati.") && !k.equals("rati.projectStack"))
                jcmd.add("-D" + k + "=" + System.getProperty(k));
        // The §8 stack-projection cap is a property of the question: prove() asks for it
        // (it only speeds up / occasionally strengthens a termination proof), while the
        // non-termination cross-check must NOT project (projection over-approximates, so
        // a recurrent set on the projected ITS could be spurious).
        jcmd.add("-Drati.projectStack=" + project);
        jcmd.add("-Djava.library.path=" + lib.getAbsolutePath());
        jcmd.add("--enable-native-access=ALL-UNNAMED");
        jcmd.add("-jar");
        jcmd.add(jar.getAbsolutePath());
        jcmd.add(koatFile.getAbsolutePath());
        jcmd.add("--quiet");
        // ulimit -t sets RLIMIT_CPU on the shell; exec replaces it with java, which
        // inherits the limit (and is charged across all its threads). exec "$@" keeps
        // every argument intact (no re-quoting). $0 is a label.
        List<String> cmd = new ArrayList<String>();
        cmd.add("/bin/sh");
        cmd.add("-c");
        cmd.add("ulimit -t " + cpuCap + "; exec \"$@\"");
        cmd.add("bcterm-rati");
        cmd.addAll(jcmd);
        long __t0 = System.nanoTime();
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.environment().merge("LD_LIBRARY_PATH", lib.getAbsolutePath(),
                    (old, add) -> add + File.pathSeparator + old);
            pb.redirectErrorStream(true);
            p = pb.start();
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
            if (!p.waitFor(wallCap, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                System.err.println("[RaTI] wall backstop " + wallCap + "s reached (hung without CPU?)");
                return RC_TIMEOUT;
            }
            drainer.join(1000);
            int exit = p.exitValue();
            if (System.getProperty("bcterm.ratiSpawnLog") != null)
                System.err.println("[rati-spawn] " + ((System.nanoTime() - __t0) / 1_000_000) + " ms exit=" + exit);
            // The child was killed at the CPU cap: SIGXCPU (soft RLIMIT_CPU → 128+24)
            // or SIGKILL (hard limit / our destroy → 128+9). Both ⇒ sound UNKNOWN.
            if (exit == 152 || exit == 137) {
                System.err.println("[RaTI] CPU cap " + cpuCap + "s reached");
                return RC_TIMEOUT;
            }
            if (exit != 0 && exit != 1 && exit != 3) {
                String out;
                synchronized (buf) { out = buf.toString(StandardCharsets.UTF_8).trim(); }
                System.err.println("[RaTI] error (exit " + exit + "): " + out);
            }
            return exit;
        } catch (IOException | InterruptedException e) {
            // Cancellation (Future.cancel(true) from the parallel cascade) interrupts the
            // waiting thread here — kill the orphaned RaTI child rather than leak it, and
            // restore the interrupt so the pool can shut down cleanly.
            if (p != null) p.destroyForcibly();
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            else System.err.println("[RaTI] error: " + e.getMessage());
            return RC_ERROR;
        }
    }

    /**
     * Cross-validation probe: asks RaTI to <em>prove the ITS non-terminating</em>
     * (its recurrent-set / Frohn-Giesl engine), rather than to rank it. This is the
     * disagreement channel for {@link fr.univreunion.bcterm.Main} {@code --cross-check}:
     * if RaTI proves the very ITS the affine backend reports TERMINATES to be
     * non-terminating, the two backends disagree on that instance (both analyse the
     * same path-length ITS, and RaTI's NONTERMINATES is sound about it — recurrent set
     * verified by Farkas and a concrete integer entry state re-checked by BigInteger
     * substitution).
     *
     * <p>Unlike iRankFinder's {@code -nt} engines (empirically inert on these ITSs),
     * RaTI's recurrent-set search does fire here — e.g. it disproves the divergent
     * self-recursion {@code SlotCat2.spin}. A sound over-approximation in the safe
     * direction: a {@code true} here only flags a disagreement (and keeps the affine
     * verdict out of the portfolio for that method), never accepts a wrong one.
     *
     * @return {@code true} iff RaTI emits {@code NONTERMINATES} (exit code 3);
     *         {@code false} on TERMINATES/UNKNOWN/timeout/any failure.
     */
    public boolean provesNonTermination(File koatFile) {
        if (!jar().isFile()) return false;
        // The cross-check needs the unprojected ITS: stack projection over-approximates,
        // so a recurrent set found on the projected system could be spurious. exit 3 =
        // NONTERMINATES. (prove() uses the projected run, cached under a separate key.)
        return runRati(koatFile, 0, false) == 3;
    }

    /**
     * Whether RaTI's non-termination of the in-process ITS lifts to a SOUND
     * <em>program-level</em> NONTERMINATES — the realizability certificate of
     * {@link NonTermRealizability}: an all-{@link fr.univreunion.bcterm.its.ItsTransition#isExact()
     * EXACT}, stationary recurrent witness reached from a concrete entry, so the
     * infinite ITS run is a genuine concrete one despite the path-length
     * over-approximation. Runs only on the in-process object-handoff path (the
     * exactness map is keyed by the translated transition identities), returning
     * {@code false} otherwise or on any fault — so it can only ever ADD a proven
     * non-termination, never turn a terminating verdict unsound.
     */
    public boolean certifiesNonTermination(IntegerTransitionSystem bcIts, String entry) {
        if (bcIts == null || entry == null || !inProcess()) return false;
        try {
            RatiItsBridge.Tagged tg = RatiItsBridge.toRatiTagged(bcIts, entry, cutEntries);
            fr.univreunion.rati.ranking.FarkasRanking.Certificate cert =
                    fr.univreunion.rati.ranking.FarkasRanking.proveWithCertificate(
                            tg.its, RatiItsBridge.INIT);
            return NonTermRealizability.certify(cert, tg.exact);
        } catch (LinkageError | RuntimeException e) {
            return false;   // rati/Apron not loadable in-process, or a prover fault
        }
    }
}
