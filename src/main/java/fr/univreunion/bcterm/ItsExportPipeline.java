package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import fr.univreunion.bcterm.clp.ClpPlExporter;
import fr.univreunion.bcterm.clp.ExportOptions;
import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.BinTermProver;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * The whole-program ITS export machinery, extracted from {@link Main} (SMELL-01):
 * the fork-vs-in-process dispatch, the throwaway export subprocess (both the parent
 * side and the {@code --__its-fork} child side), the RaTI-backed clause-(6)
 * divergent-drop refinement, and the cTI first pass that certifies universally
 * terminating callees for the CLP(PL) drop. The produced ITS is byte-identical
 * whichever path runs; only RAM/locality differ.
 */
final class ItsExportPipeline {

    private ItsExportPipeline() {}

    /**
     * The {@code --__its-fork=<out>} child side: computes the whole-program ITS (the
     * only Apron-heavy phase) and serialises it to {@code forkOut}, then returns so the
     * child JVM exits and the OS reclaims every native polyhedron. See {@link #build}.
     */
    static void runForkChild(Program program, String forkOut, boolean dropAtExport,
            boolean timePhases, double msLoad) throws IOException {
        long __tChildExp0 = System.nanoTime();
        ItsExporter.Result r;
        if (dropAtExport && RatiProver.isAvailable()) {
            // Collect drop candidates DURING the initial export (sink threaded in),
            // so the refinement reuses them instead of re-running the fixpoint.
            java.util.Set<String> candidates = new java.util.LinkedHashSet<String>();
            r = ItsExporter.export(program, java.util.Collections.<String>emptySet(), candidates);
            r = refineWithDivergentDrop(program, r, candidates);
        } else {
            r = ItsExporter.export(program);
        }
        // Attach the numeric closed-world entries HERE, where the BuildState (transient,
        // never serialised) is still live: the guarded koat_numinit locations travel
        // inside the ITS and the entry map rides the Result, so the parent's verdict
        // loop gets the same numeric tier a mono-class in-process run has.
        if (!"false".equals(System.getProperty("bcterm.numericClosedWorld", "true")))
            ItsExporter.attachNumericPreconditions(r);
        java.util.List<String> unsupported = new java.util.ArrayList<String>();
        for (Method m : program.getMethods().values()) {
            if (m.isUnsupported()) unsupported.add(m.presentationName());
        }
        try (java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(
                new java.io.BufferedOutputStream(new java.io.FileOutputStream(forkOut)))) {
            oos.writeObject(new ExportPayload(r, unsupported));
        }
        if (timePhases) {
            // Fig.17-comparable export-side split, printed from the child where the
            // PA (cyclicity/preliminary) and PL (return-summary/path-length) fixpoints
            // actually run — the parent's forked path only deserialises and so reports 0.
            double __paC = fr.univreunion.bcterm.clp.ItsExporter.paMillis();
            double __plC = fr.univreunion.bcterm.clp.ItsExporter.plMillis();
            double __expC = (System.nanoTime() - __tChildExp0) / 1e6;
            System.err.printf(
                "[timeJulia-export] PR=%.0f PA=%.0f PL=%.0f export-other=%.0f export-total=%.0f ms%n",
                msLoad, __paC, __plC, Math.max(0.0, __expC - __paC - __plC), __expC);
        }
    }

    /**
     * Builds the whole-program ITS. For a large program the build's transient native
     * Apron memory outpaces the Cleaner, so it runs in a throwaway subprocess that
     * frees it all on exit ({@link #forkItsExport}); small inputs export in-process
     * (no fork overhead, identical result). The RaTI-backed clause-(6) drop — a callee
     * RaTI certifies terminating never diverges, so its divergent edge is infeasible
     * and removed, letting a straight-line caller (Diff.main) rank — runs inside
     * whichever path.
     */
    static ItsExporter.Result build(String[] args, Program program, boolean dropAtExport) {
        if (shouldForkExport(program)) {
            return forkItsExport(args, program, dropAtExport);
        }
        if (dropAtExport && RatiProver.isAvailable()) {
            // Harvest drop candidates in the same export that builds the ITS (sink
            // threaded in), so refineWithDivergentDrop reuses them rather than running
            // a second full ReturnSummaries fixpoint just to collect the set.
            java.util.Set<String> candidates = new java.util.LinkedHashSet<String>();
            ItsExporter.Result its =
                    ItsExporter.export(program, java.util.Collections.<String>emptySet(), candidates);
            return refineWithDivergentDrop(program, its, candidates);
        }
        return ItsExporter.export(program);
    }

    /**
     * Def 50/51 first pass: writes the FULL sound CLP (all divergent clauses present)
     * to {@code plFile} and returns the {@code functorBase()}s of the callees that
     * terminate for EVERY input — their default-context predicate {@code m_<base>}
     * proves terminating over that CLP. Those are exactly the callees whose divergent
     * clause (6) may be soundly dropped (a universally terminating callee can never
     * cause the caller to diverge). Only the small set of candidate callees collected
     * at composed-eligible sites is proved, not every method. Best-effort: any I/O
     * failure yields an empty set (no drop). When the returned set is empty, the CLP
     * already in {@code plFile} is the final one (no re-export needed).
     */
    static java.util.Set<String> certifyUniversalCallees(Program program, File plFile) {
        // Collect the candidate callees (those at composed-eligible sites) DURING the
        // pass-1 export, so we prove only that small set — not every method. The
        // collector and the (empty) drop set are passed per-export via ExportOptions
        // rather than through global mutable state.
        java.util.Set<String> candidates = new java.util.LinkedHashSet<String>();
        java.util.Set<String> certified = new java.util.LinkedHashSet<String>();
        try {
            try (PrintWriter pw = new PrintWriter(plFile)) {
                pw.print(ClpPlExporter.export(program, ExportOptions.collecting(candidates)));
            }
            BinTermProver cti = new BinTermProver();
            for (String base : new java.util.LinkedHashSet<String>(candidates)) {
                if (cti.prove(plFile, "m_" + base) == TerminationResult.TERMINATES) {
                    certified.add(base);
                }
            }
        } catch (IOException e) {
            return java.util.Collections.emptySet();
        }
        return certified;
    }

    /**
     * Re-exports the whole-program ITS with the RaTI-backed clause-(6) drop applied: the
     * sound analogue of {@link #certifyUniversalCallees} (which backs the cTI .pl drop)
     * for callees cTI cannot certify. A pure collecting pass enumerates the in-program
     * callees (divergent-edge targets); each one's DEFAULT (worst-case, all-inputs)
     * sub-system is certified terminating with RaTI <em>on the drop-free ITS</em>; the
     * certified callees' divergent edges are then dropped in a re-export. Because a
     * certified callee can never diverge, its divergent edge is infeasible and removing
     * it keeps the ITS a sound over-approximation — so a caller whose only infinite path
     * was that edge (Diff.main) becomes rankable. Returns the original ITS unchanged when
     * nothing qualifies (no candidates, or none certified), so it is a no-op elsewhere.
     */
    private static ItsExporter.Result refineWithDivergentDrop(Program program,
            ItsExporter.Result its, java.util.Set<String> candidates) {
        if (its == null) return its;
        // candidates are harvested during the caller's INITIAL export (a sink threaded
        // through the export that already runs), so we no longer launch a full second
        // ReturnSummaries fixpoint here purely to collect them — at whole-jar scale that
        // discarded fixpoint was ~1/3 of the export wall-clock. The set is identical, so
        // the resulting ITS is byte-for-byte the same; only the drop re-export below (when
        // some callee actually qualifies) rebuilds, exactly as before.
        if (candidates.isEmpty()) return its;
        RatiProver rati = new RatiProver();
        java.util.Map<String, String> nameByBase = new java.util.HashMap<String, String>();
        for (Method m : program.getMethods().values()) {
            nameByBase.put(m.functorBase(), m.presentationName());
        }
        // Resolve each candidate to a known in-program method ONCE; external/unresolved
        // callees (no name) are never droppable. Preserve candidate iteration order so the
        // droppable set — and thus the re-exported ITS — is identical regardless of how the
        // proofs are scheduled.
        java.util.List<String> toProve = new java.util.ArrayList<String>();
        for (String base : candidates) {
            if (nameByBase.get(base) != null) toProve.add(base);
        }
        java.util.Set<String> droppable = new java.util.LinkedHashSet<String>();
        long __tcp = System.nanoTime();
        // As in the ranking cascade, parallel drop-proofs are safe only while each RaTI call is
        // a separate process. With the in-process handoff they share this JVM's native Apron,
        // which is not concurrent-safe, so serialise them when in-process is live (the default).
        boolean inProc = !"false".equalsIgnoreCase(System.getProperty("bcterm.ratiInProcess", "true"));
        boolean parallel = !"false".equals(System.getProperty("bcterm.rankParallel"))
                && !inProc
                && toProve.size() > 1;
        if (parallel) {
            // Each callee proof is an independent RaTI sub-process reading the (read-only)
            // shared ITS, and RaTI is a pure function of its KoAT bytes (cache is a
            // ConcurrentHashMap, temp files are unique) — so proving the candidates
            // concurrently changes only the wall-clock, not which ones rank. The droppable
            // verdict is order-independent (a set), so the re-exported ITS is byte-identical
            // to the sequential drop. Sized to the cores, like the ranking cascade pool.
            int threads = Integer.getInteger("bcterm.rankThreads",
                    Math.max(3, Runtime.getRuntime().availableProcessors()));
            ExecutorService pool = Executors.newFixedThreadPool(
                    Math.min(threads, toProve.size()), r -> {
                        Thread t = new Thread(r, "rati-drop");
                        t.setDaemon(true);
                        return t;
                    });
            try {
                java.util.Map<String, Future<TerminationResult>> futures =
                        new java.util.LinkedHashMap<String, Future<TerminationResult>>();
                for (final String base : toProve) {
                    final String name = nameByBase.get(base);
                    futures.put(base, pool.submit(() -> RankingCascade.proveRanking(rati, its, name)));
                }
                for (Map.Entry<String, Future<TerminationResult>> e : futures.entrySet()) {
                    if (RankingCascade.await(e.getValue()) == TerminationResult.TERMINATES) droppable.add(e.getKey());
                }
            } finally {
                pool.shutdownNow();
            }
        } else {
            for (String base : toProve) {
                String name = nameByBase.get(base);
                if (RankingCascade.proveRanking(rati, its, name) == TerminationResult.TERMINATES) {
                    droppable.add(base);
                }
            }
        }
        if (Boolean.getBoolean("bcterm.timeMethods")) {
            System.err.printf("[timeDrop] candidateProve=%.0fms candidates=%d droppable=%d reExport=%b parallel=%b%n",
                    (System.nanoTime() - __tcp) / 1e6, candidates.size(), droppable.size(),
                    !droppable.isEmpty(), parallel);
        }
        if (droppable.isEmpty()) return its;
        // Reuse the drop-independent state already built for `its` (cyclicity, contexts,
        // guaranteed, and crucially the ReturnSummaries fixpoint — ~57% of export wall-clock
        // at whole-jar scale). The drop only suppresses divergent edges in the buildLoop, so
        // this is byte-identical to a fresh export(program, droppable, null) but skips the
        // second fixpoint. Fall back to a full export if the state is absent (e.g. an `its`
        // deserialized from the fork, which never reaches this in-process path anyway).
        if (its.state != null) return ItsExporter.buildFrom(its.state, droppable, null, false);
        return ItsExporter.export(program, droppable, null);
    }

    /** Cross-process carrier for the ITS-export subprocess result (see forkItsExport). */
    private static final class ExportPayload implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        final ItsExporter.Result result;
        /** presentationName of each method the child's analysis marked unsupported. */
        final java.util.List<String> unsupported;
        ExportPayload(ItsExporter.Result result, java.util.List<String> unsupported) {
            this.result = result;
            this.unsupported = unsupported;
        }
    }

    /**
     * Whether to build the whole-program ITS in a throwaway subprocess rather than in
     * this JVM. The ITS build is the only Apron-heavy phase; at whole-jar scale its
     * transient native polyhedra accumulate faster than the Cleaner frees them, so a
     * long-lived process bloats by gigabytes. Isolating it lets the OS reclaim that
     * memory wholesale on the child's exit. Gated on program size so the common
     * small-input path (and the test suite) keeps exporting in-process with no fork
     * overhead. Override with {@code -Dbcterm.forkExport=always|never} or the method
     * threshold {@code -Dbcterm.forkExportThreshold} (default 600).
     */
    private static boolean shouldForkExport(Program program) {
        String mode = System.getProperty("bcterm.forkExport", "auto");
        if (mode.equals("never")) return false;
        if (mode.equals("always")) return true;
        int threshold = Integer.getInteger("bcterm.forkExportThreshold", 600).intValue();
        return program.getMethods().size() >= threshold;
    }

    /**
     * Builds the whole-program ITS (with the RaTI divergent drop) in a child JVM that
     * exits afterward, so every native Apron polyhedron is freed by the OS instead of
     * lingering in this process. Re-execs {@link Main} with {@code --__its-fork=<tmp>}
     * plus the original arguments; the child {@linkplain ItsExporter#export exports} and
     * serialises an {@link ExportPayload}, which we read back here. The result is byte-for
     * -byte the same ITS an in-process export would produce. On any failure we fall back
     * to an in-process export so a fork problem never costs a verdict (only the RAM
     * benefit). The child inherits the parent's effective heap budget so one -Xmx bounds
     * the whole tree and GC — and thus Apron's Cleaner — keeps pace with allocation;
     * override with -Dbcterm.forkExportXmx=&lt;size&gt; or =none for an uncapped child.
     */
    private static ItsExporter.Result forkItsExport(String[] args, Program program, boolean dropAtExport) {
        File tmp = null;
        try {
            tmp = File.createTempFile("bcterm-its", ".ser");
            String javaBin = System.getProperty("java.home") + File.separator + "bin"
                    + File.separator + "java";
            java.util.List<String> cmd = new java.util.ArrayList<String>();
            cmd.add(javaBin);
            // The child gets the parent's effective heap budget unless overridden: an
            // uncapped child balloons to the JVM's ergonomic default (1/4 of machine RAM)
            // during the Apron-heavy build, so a single user-facing -Xmx must bound the
            // whole process tree. -Dbcterm.forkExportXmx=none restores the uncapped child.
            String xmx = System.getProperty("bcterm.forkExportXmx", "");
            if (xmx.isEmpty()) {
                cmd.add("-Xmx" + (Runtime.getRuntime().maxMemory() >> 20) + "m");
            } else if (!xmx.equals("none")) {
                cmd.add("-Xmx" + xmx);
            }
            // Pace the export's transient native Apron allocation so the child's peak RSS
            // stays bounded (see ReturnSummaries' bcterm.gcEveryUnits). Default cadence is
            // applied only in the subprocess, leaving the in-process path untouched.
            String gcEvery = System.getProperty("bcterm.forkExportGcEvery", "40");
            if (!gcEvery.equals("0")) cmd.add("-Dbcterm.gcEveryUnits=" + gcEvery);
            // Diagnostic hook: -Dbcterm.forkJfr=<file> records a Java Flight Recorder
            // profile of the export subprocess (where the path-length fixpoint runs) so
            // its hot methods can be inspected. Inert when unset; profiling only.
            String jfr = System.getProperty("bcterm.forkJfr", "");
            if (!jfr.isEmpty()) {
                cmd.add("-XX:StartFlightRecording=filename=" + jfr
                        + ",settings=profile,dumponexit=true");
            }
            // Forward the caller's bcterm.* tuning (dimensionality cap, memo bypass, …) to
            // the child: the export — and so the §8 cap in PLPolyhedron — runs there, not
            // here, so an override set on the parent JVM would otherwise be silently lost
            // and the child would fall back to defaults. gcEveryUnits is set explicitly
            // above (subprocess-only cadence) and must not be overwritten by a parent value.
            for (String name : System.getProperties().stringPropertyNames()) {
                if (name.startsWith("bcterm.") && !name.equals("bcterm.gcEveryUnits")) {
                    cmd.add("-D" + name + "=" + System.getProperty(name));
                }
            }
            cmd.add("-cp");
            cmd.add(System.getProperty("java.class.path"));
            cmd.add(Main.class.getName());
            cmd.add("--__its-fork=" + tmp.getAbsolutePath());
            for (String a : args) cmd.add(a);
            Process p = new ProcessBuilder(cmd).inheritIO().start();
            int code = p.waitFor();
            if (code != 0) throw new IOException("ITS-export subprocess exited with " + code);
            ExportPayload payload;
            try (java.io.ObjectInputStream ois = new java.io.ObjectInputStream(
                    new java.io.BufferedInputStream(new java.io.FileInputStream(tmp)))) {
                payload = (ExportPayload) ois.readObject();
            }
            if (!payload.unsupported.isEmpty()) {
                java.util.Set<String> unsup = new java.util.HashSet<String>(payload.unsupported);
                for (Method m : program.getMethods().values()) {
                    if (unsup.contains(m.presentationName())) {
                        m.markUnsupported("analysis failed (in ITS-export subprocess)");
                    }
                }
            }
            return payload.result;
        } catch (Exception ex) {
            System.err.println("[BCTerm] ITS-export subprocess failed (" + ex
                    + ") — falling back to in-process export");
            if (dropAtExport && RatiProver.isAvailable()) {
                java.util.Set<String> candidates = new java.util.LinkedHashSet<String>();
                ItsExporter.Result r =
                        ItsExporter.export(program, java.util.Collections.<String>emptySet(), candidates);
                return refineWithDivergentDrop(program, r, candidates);
            }
            return ItsExporter.export(program);
        } finally {
            if (tmp != null) tmp.delete();
        }
    }
}
