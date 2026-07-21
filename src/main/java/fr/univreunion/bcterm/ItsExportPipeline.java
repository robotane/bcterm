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
     * Read timeout on an accepted IPC socket, in ms. This is a deadlock backstop, NOT an
     * analysis cap: {@code ServerSocket.setSoTimeout} only bounds {@code accept()}, so a child
     * that hangs (native deadlock) without closing its socket would otherwise block the parent
     * forever on {@code readObject()}. Sized an order of magnitude above the largest measured
     * gap between two streamed fragments (the giant big-jar fragment builds in ~410 s), so it
     * cannot fire on a merely slow build — a legitimate long build must never be turned into
     * an export failure.
     */
    private static final int IPC_READ_TIMEOUT_MS = 3_600_000;

    /**
     * The {@code --__its-fork=<out>} child side: computes the whole-program ITS (the
     * only Apron-heavy phase) and serialises it to {@code forkOut}, then returns so the
     * child JVM exits and the OS reclaims every native polyhedron. See {@link #build}.
     */
    static void runForkChild(Program program, String forkOut, boolean dropAtExport,
            boolean timePhases, double msLoad) throws IOException {
        maybeInjectSummaries();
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
     * The {@code --__its-stream=<port>} child side (chantier (c) overlap): connects back to
     * the parent's loopback server, sets a stream sink so {@link ItsExporter} emits a
     * {@link ItsExporter.StreamHeader} then each per-method fragment the instant it is built
     * (callees-first under {@code -Dbcterm.streamExport}), and finally writes the authoritative
     * {@link ExportPayload} as the closing message. The parent proves each method as soon as
     * its reachable closure has streamed in, overlapping the ~22 s proof under the ~29 s build.
     * Requires the single-pass export (no divergent-drop re-export, which would stream a method
     * twice); the parent only selects this path when {@code dropAtExport} is off.
     */
    static void runStreamChild(Program program, int port, boolean timePhases, double msLoad)
            throws IOException {
        maybeInjectSummaries();
        long __tChildExp0 = System.nanoTime();
        try (java.net.Socket sock = new java.net.Socket(
                java.net.InetAddress.getLoopbackAddress(), port);
             java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(
                new java.io.BufferedOutputStream(sock.getOutputStream()))) {
            // reset() after every message: without it ObjectOutputStream caches each written
            // object graph (the handle table), pinning every streamed fragment in the child's
            // heap for the whole export and defeating the point of streaming.
            ItsExporter.setStreamSink(msg -> {
                try { oos.writeObject(msg); oos.reset(); }
                catch (IOException e) { throw new java.io.UncheckedIOException(e); }
            });
            ItsExporter.Result r;
            try {
                r = ItsExporter.export(program);
            } finally {
                ItsExporter.setStreamSink(null);
            }
            if (!"false".equals(System.getProperty("bcterm.numericClosedWorld", "true")))
                ItsExporter.attachNumericPreconditions(r);
            java.util.List<String> unsupported = new java.util.ArrayList<String>();
            for (Method m : program.getMethods().values()) {
                if (m.isUnsupported()) unsupported.add(m.presentationName());
            }
            oos.writeObject(new ExportPayload(r, unsupported));
            oos.flush();
        }
        if (timePhases) {
            double __paC = fr.univreunion.bcterm.clp.ItsExporter.paMillis();
            double __plC = fr.univreunion.bcterm.clp.ItsExporter.plMillis();
            double __expC = (System.nanoTime() - __tChildExp0) / 1e6;
            System.err.printf(
                "[timeJulia-export] PR=%.0f PA=%.0f PL=%.0f export-other=%.0f export-total=%.0f ms%n",
                msLoad, __paC, __plC, Math.max(0.0, __expC - __paC - __plC), __expC);
        }
    }

    /**
     * The {@code --__its-prepass=<file>} child side (3-process pre-pass, process P1): runs the
     * return-summary fixpoint ONCE — the ~3–4 GB off-heap, wall-dominant phase — and serialises
     * its finalised table ({@link ItsExporter#computeSummarySnapshot}, a
     * {@code Map<functor, PLPolyhedron.SerForm>}) to {@code out}, then returns so the JVM exits
     * and the OS reclaims the native fixpoint. The fragment builder(s) P2 read this file and
     * inject the table ({@link #maybeInjectSummaries}) so they never allocate the fixpoint — which
     * is what lets K builders run within a bounded machine (each duplicating the fixpoint is the
     * measured K-process memory wall) and lets the build overlap the pre-pass across processes.
     */
    static void runPrepassChild(Program program, String out, boolean timePhases, double msLoad)
            throws IOException {
        long t0 = System.nanoTime();
        java.util.HashMap<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm>
                snapshot = ItsExporter.computeSummarySnapshot(program);
        try (java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(
                new java.io.BufferedOutputStream(new java.io.FileOutputStream(out)))) {
            oos.writeObject(snapshot);
        }
        if (timePhases) {
            System.err.printf("[timeJulia-prepass] PR=%.0f summaries=%d prepass-total=%.0f ms%n",
                    msLoad, snapshot.size(), (System.nanoTime() - t0) / 1e6);
        }
    }

    /**
     * Fragment-builder side (P2) of the 3-process pre-pass: if {@code -Dbcterm.injectSummariesFile}
     * names a summary snapshot shipped by P1, load it and set it as {@link ItsExporter}'s injected
     * table so {@link ItsExporter#export} skips the fixpoint. Best-effort: any load failure leaves
     * the builder computing summaries locally (correct, just without the 3-process benefit).
     */
    private static void maybeInjectSummaries() {
        String f = System.getProperty("bcterm.injectSummariesFile", "");
        if (f.isEmpty()) return;
        try (java.io.ObjectInputStream ois = new java.io.ObjectInputStream(
                new java.io.BufferedInputStream(new java.io.FileInputStream(f)))) {
            @SuppressWarnings("unchecked")
            Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm> ser =
                    (Map<String, fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron.SerForm>)
                            ois.readObject();
            // Lazy: reconstruct native summaries only as the build reads them (get-only at
            // composed call sites), so K shards don't each duplicate the whole native table
            // (the measured shard-phase memory wall).
            ItsExporter.setInjectedSummaries(ItsExporter.lazySummaries(ser));
        } catch (Exception e) {
            System.err.println("[BCTerm] inject-summaries load failed (" + e
                    + ") — builder computes summaries locally");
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

    /** The whole-program ITS plus, for the streamed-overlap path, the per-method verdicts
     *  proved DURING the export (null memo = no overlap ran; VerdictLoop proves normally). */
    static final class Built {
        final ItsExporter.Result its;
        final Map<String, RankingCascade.CascadeOutcome> streamMemo;
        Built(ItsExporter.Result its, Map<String, RankingCascade.CascadeOutcome> streamMemo) {
            this.its = its;
            this.streamMemo = streamMemo;
        }
    }

    /**
     * Whether the export runs as a streamed overlap (chantier (c)): the child exports in its
     * own address space (Apron isolation, as {@link #forkItsExport}) but streams per-method
     * fragments as they build, and the parent proves each method the instant its reachable
     * closure has arrived — so the ~22 s proof overlaps the ~29 s build instead of following
     * it. Default ON ({@code -Dbcterm.streamOverlap=false} to disable) and only for the forked,
     * single-pass (drop-free), RaTI-ranking configuration: the drop re-export would stream a
     * method twice, and only the RaTI cascade is reproduced by the overlap prover. Any failure
     * of the streamed path falls back to a plain build, so the default can never cost a verdict.
     */
    private static boolean shouldStreamOverlap(Program program, boolean dropAtExport,
            Main.Backend backend) {
        return Boolean.parseBoolean(System.getProperty("bcterm.streamOverlap", "true"))
                && !dropAtExport
                && backend == Main.Backend.RANKING
                && RatiProver.isAvailable()
                && shouldForkExport(program);
    }

    /**
     * Builds the ITS, overlapping the proof under the export when {@code -Dbcterm.streamOverlap}
     * selects it; otherwise the ordinary {@link #build}. Any failure of the streamed path falls
     * back to a plain build (and an empty memo), so an overlap problem never costs a verdict.
     */
    static Built buildOverlap(String[] args, Program program, boolean dropAtExport,
            Main.Backend backend) {
        // K-process build (-Dbcterm.exportProcs=K, default 1=off): partition the per-fragment
        // build across K shard children (each ~1/K native Apron peak, so no single child OOMs at
        // whole-jar scale, and the build wall is ~total/K). Same drop-free forked configuration
        // as the streamed overlap, and byte-identical to a single build (index-ordered merge).
        // Falls back to the ordinary build on any failure, so it can never cost a verdict.
        // 3-process pre-pass (-Dbcterm.prepass3proc, default OFF): run the return-summary fixpoint
        // once in P1 and ship its finalised table; the fragment builder(s) P2 inject it and skip
        // the ~3–4 GB off-heap fixpoint. Composes with the K-process build (-Dbcterm.exportProcs):
        // each shard becomes fixpoint-free, so K builders fit a bounded machine. Falls back to the
        // ordinary path on any failure, so it can never cost a verdict.
        if (Boolean.getBoolean("bcterm.prepass3proc") && !dropAtExport && shouldForkExport(program)) {
            try {
                return prepass3ProcExport(args, program, dropAtExport, backend);
            } catch (Exception ex) {
                System.err.println("[BCTerm] 3-process pre-pass export failed (" + ex
                        + ") — falling back to plain build");
            }
        }
        int procs = Integer.getInteger("bcterm.exportProcs", 1).intValue();
        if (procs > 1 && !dropAtExport && shouldForkExport(program)) {
            try {
                return shardedItsExport(args, program, procs, backend);
            } catch (Exception ex) {
                System.err.println("[BCTerm] sharded export failed (" + ex
                        + ") — falling back to plain build");
            }
        }
        if (shouldStreamOverlap(program, dropAtExport, backend)) {
            try {
                return streamItsExport(args, program);
            } catch (Exception ex) {
                System.err.println("[BCTerm] streamed-overlap export failed (" + ex
                        + ") — falling back to plain build");
            }
        }
        return new Built(build(args, program, dropAtExport), null);
    }

    /**
     * The {@code --__its-shard=<port>,<id>,<count>} child side (K-process build): connects
     * back to the parent's loopback server, restricts {@link ItsExporter} to build only the
     * fragments the cost-balanced (LPT) partition assigns to this shard via
     * {@link ItsExporter#setExportShard} — NOT a round-robin {@code i % count == id} residue,
     * which left one shard carrying ~= the whole mono build — and streams its
     * {@link ItsExporter.StreamHeader} then one {@link ItsExporter.StreamedFragment}
     * per built fragment. Closing the socket signals this shard is done — the parent merges all
     * shards' fragments by index and attaches the numeric tier itself. Because each child builds
     * only ~1/K of the fragments its transient native Apron peak is ~1/K, so no single process
     * OOMs at whole-jar scale (the mode that today forces the slow in-process fallback).
     */
    static void runShardChild(Program program, int port, int shardId, int shardCount,
            boolean timePhases, double msLoad) throws IOException {
        maybeInjectSummaries();
        long __tChildExp0 = System.nanoTime();
        try (java.net.Socket sock = new java.net.Socket(
                java.net.InetAddress.getLoopbackAddress(), port);
             java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(
                new java.io.BufferedOutputStream(sock.getOutputStream()))) {
            ItsExporter.setExportShard(shardId, shardCount);
            ItsExporter.setStreamSink(msg -> {
                try { oos.writeObject(msg); oos.reset(); }
                catch (IOException e) { throw new java.io.UncheckedIOException(e); }
            });
            try {
                ItsExporter.export(program);   // builds+streams only this shard's fragments
            } finally {
                ItsExporter.setStreamSink(null);
                ItsExporter.setExportShard(0, 1);
            }
            oos.flush();
        }
        if (timePhases) {
            double __paC = fr.univreunion.bcterm.clp.ItsExporter.paMillis();
            double __plC = fr.univreunion.bcterm.clp.ItsExporter.plMillis();
            double __expC = (System.nanoTime() - __tChildExp0) / 1e6;
            System.err.printf(
                "[timeJulia-shard] shard=%d/%d PR=%.0f PA=%.0f PL=%.0f export-other=%.0f export-total=%.0f ms%n",
                shardId, shardCount, msLoad, __paC, __plC,
                Math.max(0.0, __expC - __paC - __plC), __expC);
        }
    }

    /**
     * Parent side of the K-process build. Opens a loopback server, launches {@code K} shard
     * children ({@code --__its-shard=<port>,<id>,<K>}), and reads each child's streamed
     * {@link ItsExporter.StreamHeader} + shard fragments on its own reader thread. Once all
     * shards have arrived it places every fragment at its canonical index and runs the same
     * {@link ItsExporter#mergeStreamed} merge the streamed overlap uses — byte-identical to a
     * single-process build. The numeric closed-world tier needs the (non-serialisable) BuildState,
     * so the parent computes it CONCURRENTLY (a pure function of the program, identical to what a
     * fork child would compute) and attaches the preconditions to the merged ITS, then drops the
     * state so the parent behaves exactly like the fork/deserialised path (null state, cached
     * numeric entries). Any export-time analysis failure surfaces as a {@code failed} fragment,
     * whose method is marked unsupported (as the fork/stream path's explicit list does).
     */
    private static Built shardedItsExport(String[] args, Program program, int K,
            Main.Backend backend) throws Exception {
        boolean numeric = !"false".equals(System.getProperty("bcterm.numericClosedWorld", "true"));
        // Sequential slices (-Dbcterm.shardSequential, default OFF): run the K shard children ONE
        // AT A TIME instead of concurrently. A child's exit is the only mechanism that actually
        // reclaims its live native Apron/GMP aggregate (memos + materialised summaries; GC and
        // per-object dispose don't), so the whole-jar native peak becomes max(slice) instead of
        // sum(slices) — the memory shape the concurrent K-process build cannot reach on a bounded
        // machine. Trades build wall (K JVM startups + per-slice memo cold starts) for peak RSS.
        // The partition, fragment contents and index-ordered merge are unchanged, so the output
        // is byte-identical to the concurrent mode (itself byte-identical to a single build).
        boolean sequential = Boolean.getBoolean("bcterm.shardSequential");
        // Slice overlap (-Dbcterm.sliceOverlap, default OFF, sequential mode only): prove on
        // this thread while the current slice child builds, exactly the streamed-overlap
        // mechanism — the OverlapProver is arrival-order agnostic (a method is proved once
        // every owner fragment of its reachable closure has arrived, against the canonical
        // index-ordered partial merge), so feeding it slice streams instead of a callees-first
        // stream changes only WHEN closures complete, never the proved sub-system. Methods
        // still pending after the last slice are left to VerdictLoop (same memo contract as
        // the stream path). Recovers part of the proof wall under the build wall; the cost is
        // proof RSS on top of the live child's build peak, which is why it is opt-in.
        // Guarded like shouldStreamOverlap: the OverlapProver only reproduces the RaTI cascade,
        // so with any other backend (or RaTI unavailable) it would prove for nothing — pure
        // wasted work, no verdict risk either way.
        boolean sliceOverlap = sequential && Boolean.getBoolean("bcterm.sliceOverlap")
                && backend == Main.Backend.RANKING && RatiProver.isAvailable();
        OverlapProver prover = sliceOverlap ? new OverlapProver(program) : null;
        // Numeric-state prefetch (-Dbcterm.numericPrefetch, default OFF, sequential mode only):
        // computeState(program) is a pure function of the program that the parent otherwise runs
        // AFTER the last slice child exits — a fully serialized tail. Start it on a background
        // thread once slice 0 (the LPT-heaviest, which sets the whole-run RSS peak) has exited,
        // so it hides under the light remaining slices instead of extending the tail. The state
        // holds native Apron summaries, hence opt-in: it adds their footprint on top of one live
        // slice child. The attached preconditions are identical either way (same pure function,
        // attached at the same point), so verdicts are unchanged by construction.
        boolean numericPrefetch = sequential && numeric
                && Boolean.getBoolean("bcterm.numericPrefetch");
        java.util.concurrent.FutureTask<ItsExporter.BuildState> stateTask = null;
        try {
        try (java.net.ServerSocket server = new java.net.ServerSocket(
                0, K, java.net.InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(600_000);
            int port = server.getLocalPort();
            final java.util.List<ItsExporter.StreamHeader> headers =
                    java.util.Collections.synchronizedList(new java.util.ArrayList<ItsExporter.StreamHeader>());
            final java.util.List<ItsExporter.StreamedFragment> frags =
                    java.util.Collections.synchronizedList(new java.util.ArrayList<ItsExporter.StreamedFragment>());
            if (sequential) {
                final Object sliceDone = new Object();
                for (int id = 0; id < K; id++) {
                    java.util.List<String> cmd =
                            childCommand(args, "--__its-shard=" + port + "," + id + "," + K);
                    Process p = new ProcessBuilder(cmd).inheritIO().start();
                    // A reader-thread error, an accept() timeout, or a non-zero exit from a
                    // LATER slice must not leave THIS (or any earlier-launched) child running:
                    // an orphaned heavy JVM plus the caller's plain-build fallback is the
                    // measured double-heavy-process OOM. Guarantee this slice's child is dead
                    // before any exception leaves this iteration; a no-op once waitFor() below
                    // has already returned normally.
                    try {
                    try (java.net.Socket sock = server.accept();
                         java.io.ObjectInputStream ois = new java.io.ObjectInputStream(
                            new java.io.BufferedInputStream(sock.getInputStream()))) {
                        // Deadlock backstop, not an analysis cap (see IPC_READ_TIMEOUT_MS):
                        // server.setSoTimeout only bounds accept(); without this, a hung child
                        // blocks the parent forever on readObject()/q.take().
                        sock.setSoTimeout(IPC_READ_TIMEOUT_MS);
                        if (prover == null) {
                            while (true) {
                                Object o;
                                try { o = ois.readObject(); }
                                catch (java.io.EOFException eof) { break; }   // slice done
                                if (o instanceof ItsExporter.StreamHeader)
                                    headers.add((ItsExporter.StreamHeader) o);
                                else if (o instanceof ItsExporter.StreamedFragment)
                                    frags.add((ItsExporter.StreamedFragment) o);
                            }
                        } else {
                            // A reader thread drains the child's stream so a running proof never
                            // back-pressures its writes; this thread applies fragments and proves
                            // whenever it has caught up (the streamed-overlap cadence).
                            final java.util.concurrent.BlockingQueue<Object> q =
                                    new java.util.concurrent.LinkedBlockingQueue<Object>();
                            final Object[] rerr = new Object[1];
                            Thread rt = new Thread(() -> {
                                try {
                                    while (true) {
                                        Object o;
                                        try { o = ois.readObject(); }
                                        catch (java.io.EOFException eof) { break; }
                                        q.put(o);
                                    }
                                } catch (Exception e) {
                                    rerr[0] = e;
                                } finally {
                                    try { q.put(sliceDone); } catch (InterruptedException ignore) {}
                                }
                            }, "slice-reader-" + id);
                            rt.setDaemon(true);
                            rt.start();
                            while (true) {
                                Object o = q.take();
                                if (o == sliceDone) break;
                                if (o instanceof ItsExporter.StreamHeader) {
                                    headers.add((ItsExporter.StreamHeader) o);
                                    if (!prover.begun())
                                        prover.begin((ItsExporter.StreamHeader) o);
                                } else if (o instanceof ItsExporter.StreamedFragment) {
                                    ItsExporter.StreamedFragment f = (ItsExporter.StreamedFragment) o;
                                    frags.add(f);
                                    prover.applyFragment(f);
                                    if (q.isEmpty()) prover.proveReadyBatch();
                                }
                            }
                            rt.join();
                            if (rerr[0] != null) throw (Exception) rerr[0];
                        }
                    }
                    int code = p.waitFor();
                    if (code != 0) throw new IOException("shard-export subprocess exited with " + code);
                    if (numericPrefetch && id == 0) {
                        stateTask = new java.util.concurrent.FutureTask<ItsExporter.BuildState>(
                                () -> ItsExporter.computeState(program));
                        Thread st = new Thread(stateTask, "numeric-state-prefetch");
                        st.setDaemon(true);
                        st.start();
                    }
                    } finally {
                        if (p.isAlive()) {
                            p.destroyForcibly();
                            try { p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS); }
                            catch (InterruptedException ignore) { Thread.currentThread().interrupt(); }
                        }
                    }
                }
            } else {
            java.util.List<Process> procs = new java.util.ArrayList<Process>(K);
            // Guarantee every launched shard child is dead before an exception (reader
            // error, accept() timeout, or a sibling's non-zero exit) leaves this block —
            // otherwise the caller's plain-build fallback starts another heavy JVM while
            // these orphans are still alive (the measured double-heavy-process OOM). A
            // no-op on the normal path: every process has already exited via waitFor()
            // below by the time this finally runs.
            try {
            for (int id = 0; id < K; id++) {
                java.util.List<String> cmd =
                        childCommand(args, "--__its-shard=" + port + "," + id + "," + K);
                procs.add(new ProcessBuilder(cmd).inheritIO().start());
            }
            final Object[] rerr = new Object[1];
            java.util.List<Thread> readers = new java.util.ArrayList<Thread>(K);
            for (int c = 0; c < K; c++) {
                final java.net.Socket sock = server.accept();
                // Deadlock backstop, not an analysis cap (see IPC_READ_TIMEOUT_MS): bounds
                // readObject() the same way server.setSoTimeout bounds accept(), so a hung
                // shard child cannot block this reader thread forever.
                sock.setSoTimeout(IPC_READ_TIMEOUT_MS);
                Thread rt = new Thread(() -> {
                    try (java.io.ObjectInputStream ois = new java.io.ObjectInputStream(
                            new java.io.BufferedInputStream(sock.getInputStream()))) {
                        while (true) {
                            Object o;
                            try { o = ois.readObject(); }
                            catch (java.io.EOFException eof) { break; }   // shard done
                            if (o instanceof ItsExporter.StreamHeader)
                                headers.add((ItsExporter.StreamHeader) o);
                            else if (o instanceof ItsExporter.StreamedFragment)
                                frags.add((ItsExporter.StreamedFragment) o);
                        }
                    } catch (Exception e) {
                        rerr[0] = e;
                    }
                }, "shard-reader-" + c);
                rt.setDaemon(true);
                rt.start();
                readers.add(rt);
            }
            for (Thread rt : readers) rt.join();
            if (rerr[0] != null) throw (Exception) rerr[0];
            for (Process p : procs) {
                int code = p.waitFor();
                if (code != 0) throw new IOException("shard-export subprocess exited with " + code);
            }
            } finally {
                for (Process p : procs) {
                    if (p.isAlive()) {
                        p.destroyForcibly();
                        try { p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS); }
                        catch (InterruptedException ignore) { Thread.currentThread().interrupt(); }
                    }
                }
            }
            }
            if (headers.isEmpty()) throw new IOException("no shard header received");
            boolean timePhases = Boolean.getBoolean("bcterm.timeMethods");
            long tMerge0 = System.nanoTime();
            ItsExporter.StreamHeader header = headers.get(0);
            int n = header.workNames.size();
            ItsExporter.StreamedFragment[] byIndex = new ItsExporter.StreamedFragment[n];
            for (ItsExporter.StreamedFragment f : frags) byIndex[f.index] = f;
            ItsExporter.Result merged = ItsExporter.mergeStreamed(header, byIndex);
            if (timePhases)
                System.err.printf("[timeJulia-merge] merge=%.0f ms%n",
                        (System.nanoTime() - tMerge0) / 1e6);
            // Unsupported methods: the fork/stream child re-reports EVERY m.isUnsupported()
            // after export (load-time unmodelled ∪ export-time fragment failure) and the parent
            // re-marks each with one uniform reason. Reproduce that exactly so the report's
            // reason column is byte-identical: the parent's own program already carries the
            // load-time marks, and export-time failures arrive as failed fragments.
            java.util.Set<String> unsup = new java.util.HashSet<String>();
            for (ItsExporter.StreamedFragment f : frags)
                if (f.failed && f.methodName != null) unsup.add(f.methodName);
            for (Method m : program.getMethods().values()) {
                if (m.isUnsupported() || unsup.contains(m.presentationName()))
                    m.markUnsupported("analysis failed (in ITS-export subprocess)");
            }
            // Numeric closed-world tier: its BuildState is a pure function of the program (the
            // same one a fork child computes), but it holds native Apron summaries — so compute
            // it HERE, after every shard child has exited and the OS has reclaimed its native
            // memory, NOT concurrently with the build (K+1 concurrent native summary copies OOM
            // the machine at whole-jar scale). Attach to the merged ITS, then drop the state so
            // the parent behaves exactly like the fork/deserialised path (null state, cached
            // numeric entries) — byte-identical, and the summaries become collectible before the
            // proof phase.
            if (numeric) {
                long tNum0 = System.nanoTime();
                try {
                    merged.state = stateTask != null ? stateTask.get()
                                                     : ItsExporter.computeState(program);
                    ItsExporter.attachNumericPreconditions(merged);
                } finally {
                    merged.state = null;
                }
                if (timePhases)
                    System.err.printf("[timeJulia-numeric] numeric=%.0f ms%s%n",
                            (System.nanoTime() - tNum0) / 1e6,
                            stateTask != null ? " (prefetched)" : "");
            }
            return new Built(merged, prover == null ? null : prover.memo());
        }
        } catch (Exception ex) {
            // On the fallback path (the caller catches and rebuilds in-process) the prefetch
            // daemon would otherwise keep materialising native Apron summaries (GB of RAM)
            // for a build result nobody uses.
            if (stateTask != null) stateTask.cancel(true);
            throw ex;
        }
    }


    /**
     * Parent side of the streamed overlap. Opens a loopback server, launches the export child
     * ({@code --__its-stream=<port>}, callees-first via {@code -Dbcterm.streamExport}), and on
     * this thread proves each method as soon as its reachable closure has streamed in (a
     * background reader thread feeds fragments so a running proof never stalls the child's
     * writes). Returns the authoritative EOF payload's ITS plus the per-method verdict memo.
     */
    private static Built streamItsExport(String[] args, Program program) throws Exception {
        // The child builds fragments callees-first so a method's closure arrives before the
        // method; forwarded through childCommand's bcterm.* copy. Restored in `finally` so a
        // failure here (falling back to a plain build, possibly forking another child) never
        // leaves the bottom-up build order stuck on for every later export in this process.
        String prevStreamExport = System.getProperty("bcterm.streamExport");
        System.setProperty("bcterm.streamExport", "true");
        Process p = null;
        try (java.net.ServerSocket server = new java.net.ServerSocket(
                0, 1, java.net.InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(120_000);
            java.util.List<String> cmd =
                    childCommand(args, "--__its-stream=" + server.getLocalPort());
            p = new ProcessBuilder(cmd).inheritIO().start();
            OverlapProver prover = new OverlapProver(program);
            ExportPayload payload;
            try (java.net.Socket sock = server.accept();
                 java.io.ObjectInputStream ois = new java.io.ObjectInputStream(
                    new java.io.BufferedInputStream(sock.getInputStream()))) {
                // Deadlock backstop, not an analysis cap (see IPC_READ_TIMEOUT_MS): without it
                // a hung child blocks the parent forever on readObject() inside prover.run.
                sock.setSoTimeout(IPC_READ_TIMEOUT_MS);
                payload = prover.run(ois);
            }
            int code = p.waitFor();
            if (code != 0) throw new IOException("stream-export subprocess exited with " + code);
            if (payload == null) throw new IOException("stream-export ended before the payload");
            if (!payload.unsupported.isEmpty()) {
                java.util.Set<String> unsup = new java.util.HashSet<String>(payload.unsupported);
                for (Method m : program.getMethods().values()) {
                    if (unsup.contains(m.presentationName())) {
                        m.markUnsupported("analysis failed (in ITS-export subprocess)");
                    }
                }
            }
            return new Built(payload.result, prover.memo());
        } finally {
            // Guarantee the child is dead before an exception leaves this method — otherwise
            // the caller's plain-build fallback starts another heavy JVM while this one is
            // still alive (the measured double-heavy-process OOM). A no-op on the normal path:
            // the process has already exited via waitFor() above.
            if (p != null && p.isAlive()) {
                p.destroyForcibly();
                try { p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException ignore) { Thread.currentThread().interrupt(); }
            }
            if (prevStreamExport == null) System.clearProperty("bcterm.streamExport");
            else System.setProperty("bcterm.streamExport", prevStreamExport);
        }
    }

    /**
     * Parent side of the 3-process pre-pass (-Dbcterm.prepass3proc). Runs the return-summary
     * fixpoint once in the summary process P1 ({@code --__its-prepass}), which ships its finalised
     * table to a temp file and exits — freeing the ~3–4 GB off-heap fixpoint before any builder
     * starts. The fragment builder(s) P2 then run with that table injected
     * ({@code -Dbcterm.injectSummariesFile}, forwarded through {@link #childCommand}), so each
     * skips the fixpoint: reused as the K-process build ({@code -Dbcterm.exportProcs>1}) — the mode
     * whose per-shard fixpoint duplication is the measured memory wall — else the streamed overlap,
     * else a plain build. Byte-identical to a single build (the injected summaries round-trip
     * exactly and every other pre-buildLoop value is a deterministic function of the program). Any
     * failure throws and the caller falls back, so it can never cost a verdict.
     */
    private static Built prepass3ProcExport(String[] args, Program program, boolean dropAtExport,
            Main.Backend backend) throws Exception {
        File sumFile = File.createTempFile("bcterm-sum", ".ser");
        try {
            java.util.List<String> p1 =
                    childCommand(args, "--__its-prepass=" + sumFile.getAbsolutePath());
            Process pp = new ProcessBuilder(p1).inheritIO().start();
            int c1 = pp.waitFor();
            if (c1 != 0) throw new IOException("prepass P1 subprocess exited with " + c1);
            if (!sumFile.isFile() || sumFile.length() == 0)
                throw new IOException("prepass P1 produced no summary snapshot");
            System.setProperty("bcterm.injectSummariesFile", sumFile.getAbsolutePath());
            try {
                int procs = Integer.getInteger("bcterm.exportProcs", 1).intValue();
                if (procs > 1) return shardedItsExport(args, program, procs, backend);
                if (shouldStreamOverlap(program, dropAtExport, backend))
                    return streamItsExport(args, program);
                return new Built(build(args, program, dropAtExport), null);
            } finally {
                System.clearProperty("bcterm.injectSummariesFile");
            }
        } finally {
            sumFile.delete();
        }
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

    /**
     * Parent-side prover for the streamed overlap. Consumes the child's message stream on a
     * background reader thread (so a running proof never back-pressures the child's writes),
     * and on the calling thread proves each method the instant its reachable closure has
     * streamed in — the completeness rule is "every location in the closure is owned by an
     * arrived fragment", sound because each source location's out-transitions all come from a
     * single fragment named by its {@code functorBase} (owner==emitter, measured 0/7150
     * exceptions on Kitten). A method is classified acyclic/cyclic on its complete closure
     * (equivalent to the whole-ITS classification VerdictLoop uses); only cycle-reaching
     * methods are proved and memoized — acyclic ones stay for VerdictLoop's own acyclic-skip.
     * Proving runs the ordinary {@link RankingCascade} against a canonical partial merge, so a
     * memoized verdict is byte-identical to proving against the final ITS.
     */
    static final class OverlapProver {
        private final Program program;
        private final Map<String, RankingCascade.CascadeOutcome> memo =
                new java.util.HashMap<String, RankingCascade.CascadeOutcome>();

        private ItsExporter.StreamHeader header;
        private ItsExporter.StreamedFragment[] byIndex;
        private boolean[] arrived;                       // per work index
        private Map<String, Integer> baseToIdx;          // functorBase -> work index
        private Map<String, java.util.List<String>> adj; // source loc -> target locs (arrived)
        private final Map<String, Integer> ownerCache =
                new java.util.HashMap<String, Integer>();  // loc name -> work idx, or -1 external
        // Methods whose own fragment has arrived but that are not yet decided, in arrival
        // (bottom-up) order — the callee-before-caller order the cut relies on downstream.
        private final java.util.LinkedHashMap<String, Integer> pending =
                new java.util.LinkedHashMap<String, Integer>();  // method -> work index

        OverlapProver(Program program) { this.program = program; }

        Map<String, RankingCascade.CascadeOutcome> memo() { return memo; }

        /** Installs the header and sizes the arrival state; the header is a whole-program
         *  constant, so any child's copy (stream or slice) is equivalent. */
        void begin(ItsExporter.StreamHeader h) {
            header = h;
            int n = header.workNames.size();
            byIndex = new ItsExporter.StreamedFragment[n];
            arrived = new boolean[n];
            baseToIdx = new java.util.HashMap<String, Integer>();
            for (int i = 0; i < n; i++) baseToIdx.put(header.workBases.get(i), Integer.valueOf(i));
            adj = new java.util.HashMap<String, java.util.List<String>>();
        }

        boolean begun() { return header != null; }

        ExportPayload run(java.io.ObjectInputStream ois) throws Exception {
            begin((ItsExporter.StreamHeader) ois.readObject());

            java.util.concurrent.BlockingQueue<Object> q =
                    new java.util.concurrent.LinkedBlockingQueue<Object>();
            final Object[] err = new Object[1];
            Thread reader = new Thread(() -> {
                try {
                    Object o;
                    do { o = ois.readObject(); q.put(o); }
                    while (!(o instanceof ExportPayload));
                } catch (Exception e) {
                    err[0] = e;
                    try { q.put(Boolean.FALSE); } catch (InterruptedException ignore) {}
                }
            }, "stream-reader");
            reader.setDaemon(true);
            reader.start();

            ExportPayload payload = null;
            while (true) {
                Object o = q.take();
                if (o instanceof ExportPayload) { payload = (ExportPayload) o; break; }
                if (o instanceof Boolean) throw (Exception) err[0];
                applyFragment((ItsExporter.StreamedFragment) o);
                if (q.isEmpty()) proveReadyBatch();   // amortise: prove when caught up
            }
            proveReadyBatch();   // every fragment has arrived — decide the remainder
            return payload;
        }

        private void applyFragment(ItsExporter.StreamedFragment f) {
            byIndex[f.index] = f;
            arrived[f.index] = true;
            if (!f.failed && f.its != null) {
                for (fr.univreunion.bcterm.its.ItsTransition t : f.its.transitions())
                    adj.computeIfAbsent(t.source().name(), k -> new java.util.ArrayList<String>())
                       .add(t.target().name());
                if (f.entryFunctor != null) pending.put(f.methodName, Integer.valueOf(f.index));
            }
        }

        /** The work index owning a location (longest {@code functorBase} prefix), or -1 when
         *  the name resolves to no fragment (an external stub / sink — always a leaf). */
        private int owner(String loc) {
            Integer c = ownerCache.get(loc);
            if (c != null) return c.intValue();
            int best = -1, bestLen = -1;
            if (loc.startsWith("b_")) {
                String n = loc.substring(2);
                for (int i = n.indexOf('_'); i >= 0; i = n.indexOf('_', i + 1)) {
                    Integer idx = baseToIdx.get(n.substring(0, i));
                    if (idx != null && i > bestLen && restIsBlock(n.substring(i + 1))) {
                        best = idx.intValue();
                        bestLen = i;
                    }
                }
            }
            ownerCache.put(loc, Integer.valueOf(best));
            return best;
        }

        /** Whether {@code rest} is a block id optionally followed by a context suffix —
         *  {@code <digits>(__nc…|__sj…)?} — i.e. {@code loc} is {@code b_<base>_<rest>}. */
        private static boolean restIsBlock(String rest) {
            int i = 0;
            while (i < rest.length() && Character.isDigit(rest.charAt(i))) i++;
            if (i == 0) return false;
            return i == rest.length() || rest.startsWith("__nc", i) || rest.startsWith("__sj", i);
        }

        /** Whether every location reachable from {@code entry} over the arrived transitions is
         *  owned by an arrived fragment (or is an external leaf) — the closure is complete. */
        private boolean closureComplete(String entry) {
            java.util.ArrayDeque<String> todo = new java.util.ArrayDeque<String>();
            java.util.HashSet<String> seen = new java.util.HashSet<String>();
            todo.add(entry);
            seen.add(entry);
            while (!todo.isEmpty()) {
                String loc = todo.poll();
                int ow = owner(loc);
                if (ow >= 0 && !arrived[ow]) return false;   // an owner fragment is missing
                java.util.List<String> outs = adj.get(loc);
                if (outs == null) continue;                  // arrived leaf / external
                for (String t : outs) if (seen.add(t)) todo.add(t);
            }
            return true;
        }

        private void proveReadyBatch() {
            java.util.List<String> ready = new java.util.ArrayList<String>();
            for (Map.Entry<String, Integer> e : pending.entrySet()) {
                ItsExporter.StreamedFragment f = byIndex[e.getValue().intValue()];
                if (f != null && f.entryFunctor != null && closureComplete(f.entryFunctor))
                    ready.add(e.getKey());
            }
            if (ready.isEmpty()) return;
            // Canonical partial merge: the arrived fragments replayed in work-index order,
            // so each ready method's reachable sub-system is byte-identical to the final ITS's.
            ItsExporter.Result snap = ItsExporter.mergeStreamed(header, byIndex);
            java.util.Set<String> reachesCycle =
                    fr.univreunion.bcterm.its.ItsReachability.locationsReachingCycle(snap.its);
            // A fresh prover per batch: RatiProver's in-process cache keys on the ITS object,
            // so keeping one across batches would pin every (growing) partial snapshot in the
            // parent heap. Each method is proved once, so the per-batch cache loses nothing.
            RatiProver rati = new RatiProver();
            for (String name : ready) {
                pending.remove(name);
                String entry = snap.entryByMethod.get(name);
                if (entry == null) continue;
                // Acyclic methods are proved for free by VerdictLoop's acyclic-skip; do not
                // memoize them, so its byte-identical "via acyclic" line is what prints.
                if (!reachesCycle.contains(entry)) continue;
                memo.put(name, RankingCascade.rankSequential(rati, snap, name, 0L));
            }
        }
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
    /**
     * The child JVM command line for an export subprocess: the parent's heap budget, the
     * export-pacing GC cadence, optional JFR, every forwarded {@code bcterm.*} tuning flag,
     * the classpath and {@link Main}, then {@code childFlag} (e.g. {@code --__its-fork=<f>}
     * or {@code --__its-stream=<port>}) and the original arguments. Shared by the file-based
     * fork ({@link #forkItsExport}) and the streamed overlap ({@link #streamItsExport}).
     */
    private static java.util.List<String> childCommand(String[] args, String childFlag) {
        String javaBin = System.getProperty("java.home") + File.separator + "bin"
                + File.separator + "java";
        java.util.List<String> cmd = new java.util.ArrayList<String>();
        cmd.add(javaBin);
        String xmx = System.getProperty("bcterm.forkExportXmx", "");
        if (xmx.isEmpty()) {
            cmd.add("-Xmx" + (Runtime.getRuntime().maxMemory() >> 20) + "m");
        } else if (!xmx.equals("none")) {
            cmd.add("-Xmx" + xmx);
        }
        String gcEvery = System.getProperty("bcterm.forkExportGcEvery", "40");
        if (!gcEvery.equals("0")) cmd.add("-Dbcterm.gcEveryUnits=" + gcEvery);
        String jfr = System.getProperty("bcterm.forkJfr", "");
        if (!jfr.isEmpty()) {
            cmd.add("-XX:StartFlightRecording=filename=" + jfr
                    + ",settings=profile,dumponexit=true");
        }
        for (String name : System.getProperties().stringPropertyNames()) {
            if (name.startsWith("bcterm.") && !name.equals("bcterm.gcEveryUnits")) {
                cmd.add("-D" + name + "=" + System.getProperty(name));
            }
        }
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(Main.class.getName());
        cmd.add(childFlag);
        for (String a : args) cmd.add(a);
        return cmd;
    }

    private static ItsExporter.Result forkItsExport(String[] args, Program program, boolean dropAtExport) {
        File tmp = null;
        try {
            tmp = File.createTempFile("bcterm-its", ".ser");
            // The child gets the parent's effective heap budget unless overridden: an
            // uncapped child balloons to the JVM's ergonomic default (1/4 of machine RAM)
            // during the Apron-heavy build, so a single user-facing -Xmx must bound the
            // whole process tree. -Dbcterm.forkExportXmx=none restores the uncapped child.
            java.util.List<String> cmd = childCommand(args, "--__its-fork=" + tmp.getAbsolutePath());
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
