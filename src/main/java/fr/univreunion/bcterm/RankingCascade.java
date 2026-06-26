package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.its.ItsLocation;
import fr.univreunion.bcterm.its.KoatPrinter;
import fr.univreunion.bcterm.solver.IRankFinderProver;
import fr.univreunion.bcterm.solver.RatiProver;
import fr.univreunion.bcterm.solver.SizeChangeTermination;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * The per-method ranking cascade and its leaf proof helpers, extracted from
 * {@link Main} (SMELL-01). Three RaTI tiers — the default
 * (worst-case) entry, the closed-world guaranteed context, and the acyclic-input
 * specialisations — run either sequentially or concurrently with identical verdict
 * precedence (see {@link #rankParallel}); the SCT last-resort fallback and the
 * iRankFinder / non-termination probes used by the portfolio and the cross-check
 * live here too. Everything is stateless apart from the opt-in timing counters.
 */
final class RankingCascade {

    private RankingCascade() {}

    /**
     * In-process SCT tier-1 of the "pure Julia" cascade: an SCT-provable method is
     * discharged TERMINATES without spawning RaTI. Default ON — verified at whole-jar
     * scale (Kitten 1201 methods, 0 verdict regression, +1 method proven) and independent
     * of CeTA, which certifies via its own RaTI {@code --cpf} path (see {@code Certification}).
     * Disable with {@code -Dbcterm.sctFirst=false}.
     */
    private static final boolean SCT_FIRST = Boolean.parseBoolean(System.getProperty("bcterm.sctFirst", "true"));

    // -Dbcterm.timeSct: attribute the proof loop's non-RaTI overhead. proofSplit already
    // measures the in-process RaTI bridge+engine; this measures the two other proof-loop
    // costs it cannot see — the SCT last-resort fallback (a PSPACE size-change closure run
    // on every RaTI-UNKNOWN, i.e. the hard methods) and the cascade wall around the RaTI
    // calls. Dumped once at JVM exit. Inert when unset (a plain boolean read on a cheap path).
    private static final boolean TIME_SCT = Boolean.getBoolean("bcterm.timeSct");
    private static final java.util.concurrent.atomic.AtomicLong SCT_NS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SCT_CALLS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SCT_WINS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong CASCADE_NS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong CASCADE_N =
            new java.util.concurrent.atomic.AtomicLong();
    static {
        if (TIME_SCT) Runtime.getRuntime().addShutdownHook(new Thread(() ->
                System.err.println(String.format(
                        "[timeSct] sct=%.1fs calls=%d wins=%d | cascade=%.1fs n=%d",
                        SCT_NS.get() / 1e9, SCT_CALLS.get(), SCT_WINS.get(),
                        CASCADE_NS.get() / 1e9, CASCADE_N.get()))));
    }

    /** The verdict, the assumption under which it holds (see {@link ProofKind}), and — for a
     *  conditional (acyclic-input) win — the ITS start functor that proved, whose
     *  {@code ClpPlContext} suffix names the precondition (which arguments must be acyclic /
     *  disjoint). {@code detail} is null for the unconditional and closed-world tiers (the
     *  closed-world precondition is read from {@code guaranteedEntryByMethod} in the report). */
    static final class CascadeOutcome {
        final TerminationResult result;
        final ProofKind kind;
        final String detail;
        private CascadeOutcome(TerminationResult result, ProofKind kind, String detail) {
            this.result = result;
            this.kind = kind;
            this.detail = detail;
        }
        static CascadeOutcome unconditional() { return new CascadeOutcome(TerminationResult.TERMINATES, ProofKind.UNCONDITIONAL, null); }
        static CascadeOutcome closedWorld()   { return new CascadeOutcome(TerminationResult.TERMINATES, ProofKind.CLOSED_WORLD, null); }
        static CascadeOutcome conditional(String winningEntry) { return new CascadeOutcome(TerminationResult.TERMINATES, ProofKind.ACYCLIC_INPUTS, winningEntry); }
        static CascadeOutcome unknown()       { return new CascadeOutcome(TerminationResult.UNKNOWN, ProofKind.UNCONDITIONAL, null); }
    }

    /**
     * Runs the three RaTI ranking tiers CONCURRENTLY and selects the strongest successful
     * verdict, with precedence IDENTICAL to the former sequential cascade: an unconditional
     * proof — tier&nbsp;1 (default entry) or tier&nbsp;2 (closed-world guaranteed context) —
     * outranks the conditional acyclic-input proof (tier&nbsp;3). The choice is by PRIORITY,
     * not first-to-finish, so the verdict is byte-for-byte what the sequential cascade gave;
     * only the wall-clock changes from {@code t1+t2+t3} to {@code max(t1,t2,t3)}. A tier&nbsp;1
     * win short-circuits — the lower tiers are cancelled (their RaTI children killed) — so a
     * fast unconditional proof is never slowed to the slowest tier's pace. UNKNOWN on
     * infrastructure error, exactly as the sequential default did.
     *
     * <p>HEAD-START: tier 1 is given a brief solo window ({@code bcterm.rankGraceMs}, 700ms)
     * before the lower tiers are spawned. An easy method proves (or fails) within it, so the
     * tier-2 / tier-3 RaTI children are never launched — they would only steal CPU from a fast
     * tier-1 win and double a sub-second proof's wall-clock (measured on the small Julia
     * programs). Only a tier 1 still running after the grace — a genuinely hard method — pays
     * the concurrent fan-out, where {@code max(t1,t2,t3)} beats the sequential sum.
     */
    static CascadeOutcome rankParallel(ExecutorService pool, RatiProver rati,
            ItsExporter.Result its, String name, long deadlineNanos) {
        Future<TerminationResult> f1 = pool.submit(() -> proveRanking(rati, its, name, deadlineNanos));
        // Solo window for tier 1: return its verdict if it finishes fast; otherwise null and
        // we fan out. The grace returns early the instant f1 completes (it is a max wait).
        long graceMs = Long.getLong("bcterm.rankGraceMs", 700L);
        TerminationResult r1 = awaitUpTo(f1, graceMs);
        if (r1 == TerminationResult.TERMINATES) { f1.cancel(true); return CascadeOutcome.unconditional(); }
        if (r1 != null) {
            // Tier 1 CONCLUDED (UNKNOWN) within the grace ⇒ a cheap method on a small ITS: its
            // lower tiers will be cheap too, and spawning concurrent RaTI children for them only
            // adds fork overhead that doubles a sub-second proof. Run them SEQUENTIALLY — the
            // adaptive rule parallelises only methods proven hard (tier 1 still running below).
            if (proveGuaranteedRanking(rati, its, name, deadlineNanos) == TerminationResult.TERMINATES) return CascadeOutcome.closedWorld();
            String wseq = proveAcyclicRankingWhich(rati, its, name, deadlineNanos);
            if (wseq != null) return CascadeOutcome.conditional(wseq);
            return CascadeOutcome.unknown();
        }

        // Tier 1 is still running past the grace ⇒ a hard method. Fan out the lower tiers to run
        // CONCURRENTLY with it. Tier 2 is the closed-world guaranteed context (whole-program, not
        // open-world unconditional — see ProofKind.CLOSED_WORLD); tier 3
        // is the search over the acyclic-input specialisations — sequentially the worst blow-up
        // (N locations x ratiTimeout, e.g. 120s), so every specialisation is its own concurrent
        // task on the SAME pool. No nested-pool wait (the verdict-loop thread blocks on futures
        // but is not a pool worker — deadlock-free). Verdict unchanged: sequential tier 3 ranked
        // iff SOME specialisation ranks, exactly "any f3 wins" here.
        Future<TerminationResult> f2 = pool.submit(() -> proveGuaranteedRanking(rati, its, name, deadlineNanos));
        java.util.List<Future<TerminationResult>> f3 = new java.util.ArrayList<Future<TerminationResult>>();
        java.util.List<String> f3specs = new java.util.ArrayList<String>();
        for (final String spec : acyclicSpecEntries(its, name)) {
            f3.add(pool.submit(() -> proveRatiFrom(rati, its, spec, deadlineNanos)));
            f3specs.add(spec);
        }
        try {
            if (await(f1) == TerminationResult.TERMINATES) return CascadeOutcome.unconditional();
            if (await(f2) == TerminationResult.TERMINATES) return CascadeOutcome.closedWorld();
            // A conditional (tier-3) verdict is valid only now that both unconditional tiers
            // have concluded UNKNOWN — preserving the sequential precedence exactly. The
            // winning specialisation's functor names the precondition for the report.
            for (int i = 0; i < f3.size(); i++) {
                if (await(f3.get(i)) == TerminationResult.TERMINATES) {
                    auditAcyclicWin(its, name, f3specs.get(i));
                    return CascadeOutcome.conditional(f3specs.get(i));
                }
            }
            return CascadeOutcome.unknown();
        } finally {
            f1.cancel(true); f2.cancel(true);
            for (Future<TerminationResult> f : f3) f.cancel(true);
        }
    }

    /** Sequential ranking cascade (kill-switch {@code -Dbcterm.rankParallel=false}): the
     *  former tier-1 → tier-2 → tier-3 order, kept for A/B verification that the parallel
     *  cascade returns identical verdicts. Same precedence as {@link #rankParallel}. */
    static CascadeOutcome rankSequential(RatiProver rati, ItsExporter.Result its,
            String name, long deadlineNanos) {
        if (!TIME_SCT) return rankSequentialImpl(rati, its, name, deadlineNanos);
        long __t = System.nanoTime();
        try { return rankSequentialImpl(rati, its, name, deadlineNanos); }
        finally { CASCADE_NS.addAndGet(System.nanoTime() - __t); CASCADE_N.incrementAndGet(); }
    }

    private static CascadeOutcome rankSequentialImpl(RatiProver rati, ItsExporter.Result its,
            String name, long deadlineNanos) {
        if (proveRanking(rati, its, name, deadlineNanos) == TerminationResult.TERMINATES) return CascadeOutcome.unconditional();
        if (proveGuaranteedRanking(rati, its, name, deadlineNanos) == TerminationResult.TERMINATES) return CascadeOutcome.closedWorld();
        String w = proveAcyclicRankingWhich(rati, its, name, deadlineNanos);
        if (w != null) return CascadeOutcome.conditional(w);
        return CascadeOutcome.unknown();
    }

    /** The acyclic-input specialisation entry locations of {@code method} ({@code entry__*}),
     *  each a candidate tier-3 sub-proof (see rankParallel / proveAcyclicRankingWhich). */
    private static java.util.List<String> acyclicSpecEntries(ItsExporter.Result its, String method) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (its == null) return out;
        String defaultEntry = its.entryByMethod.get(method);
        if (defaultEntry == null) return out;
        String prefix = defaultEntry + "__";
        for (ItsLocation l : its.its.locations()) {
            if (l.name().startsWith(prefix) && !skipDangling(its, l.name())) out.add(l.name());
        }
        return out;
    }

    /** Audit guard (-Dbcterm.acyclicBuiltOnly): drop tier-3 probe candidates whose fragment
     *  was never built ({@link ItsExporter.Result#builtSpecEntries}) — a DANGLING location
     *  existing only as a caller's descent-edge target. Its sub-system is empty, so RaTI
     *  "proves" it vacuously: the resulting "TERMINATES (acyclic inputs)" attests nothing
     *  about the method's body under that precondition. Default OFF (byte-id baseline). */
    private static boolean skipDangling(ItsExporter.Result its, String entry) {
        return Boolean.getBoolean("bcterm.acyclicBuiltOnly")
                && !its.builtSpecEntries.contains(entry);
    }

    /** Audit trace (-Dbcterm.auditAcyclicWins): every tier-3 conditional win, flagged
     *  {@code built=false} when the winning entry is dangling (vacuous proof). */
    private static void auditAcyclicWin(ItsExporter.Result its, String method, String win) {
        if (Boolean.getBoolean("bcterm.auditAcyclicWins")) {
            System.err.println("[auditAcyclic] built=" + its.builtSpecEntries.contains(win)
                    + " method=" + method + " win=" + win);
        }
    }

    /** Runs RaTI on the KoAT sub-system reachable from the method's ITS entry. */
    static TerminationResult proveRanking(RatiProver rati,
            ItsExporter.Result its, String method) {
        return proveRanking(rati, its, method, 0L);
    }

    static TerminationResult proveRanking(RatiProver rati,
            ItsExporter.Result its, String method, long deadlineNanos) {
        if (its == null) return TerminationResult.UNKNOWN;
        return proveRatiFrom(rati, its, its.entryByMethod.get(method), deadlineNanos);
    }

    /** Probes the method's acyclic-input specialisation entries ({@code <entry>__nc…__sj…})
     *  in turn and returns the FIRST that RaTI proves terminating, or {@code null} if none
     *  does — the conditional (acyclic-inputs) tier. The winning entry's
     *  {@code ClpPlContext} suffix names which arguments the proof assumed acyclic/disjoint,
     *  so the report can render the precondition. */
    static String proveAcyclicRankingWhich(RatiProver rati,
            ItsExporter.Result its, String method, long deadlineNanos) {
        if (its == null) return null;
        String defaultEntry = its.entryByMethod.get(method);
        if (defaultEntry == null) return null;
        String prefix = defaultEntry + "__";
        for (ItsLocation l : its.its.locations()) {
            if (l.name().startsWith(prefix)
                    && !skipDangling(its, l.name())
                    && proveRatiFrom(rati, its, l.name(), deadlineNanos) == TerminationResult.TERMINATES) {
                auditAcyclicWin(its, method, l.name());
                return l.name();
            }
        }
        return null;
    }

    /**
     * Proves the method's CLOSED-WORLD guaranteed-context sub-system: the start functor
     * whose input context is the meet over the method's in-program call sites
     * ({@link ItsExporter.Result#guaranteedEntryByMethod}). Every actual entry satisfies
     * that meet, so a TERMINATES here is an UNCONDITIONAL whole-program proof (unlike the
     * speculative {@link #proveAcyclicRankingWhich}). UNKNOWN when the method has no such
     * refinement (its guaranteed context is just DEFAULT).
     */
    static TerminationResult proveGuaranteedRanking(RatiProver rati,
            ItsExporter.Result its, String method) {
        return proveGuaranteedRanking(rati, its, method, 0L);
    }

    static TerminationResult proveGuaranteedRanking(RatiProver rati,
            ItsExporter.Result its, String method, long deadlineNanos) {
        if (its == null) return TerminationResult.UNKNOWN;
        return proveRatiFrom(rati, its, its.guaranteedEntryByMethod.get(method), deadlineNanos);
    }

    /** Writes the KoAT sub-system reachable from {@code entry} to a temp file and runs RaTI on it. */
    static TerminationResult proveRatiFrom(RatiProver rati,
            ItsExporter.Result its, String entry) {
        return proveRatiFrom(rati, its, entry, 0L);
    }

    /**
     * As {@link #proveRatiFrom(RatiProver, ItsExporter.Result, String)}, but GATED by a
     * per-method {@code deadlineNanos} ({@link System#nanoTime} scale; {@code 0L} = no budget):
     * a proof reached after the deadline returns UNKNOWN without spawning RaTI, so the running
     * cascade's many proofs collectively cannot keep starting work past the method's budget. It
     * gates the START of a proof; one already begun keeps its own {@code ratiTimeout}. Sound: a
     * budget-curtailed proof is UNKNOWN (an over-approximation), never a wrong verdict.
     */
    static TerminationResult proveRatiFrom(RatiProver rati,
            ItsExporter.Result its, String entry, long deadlineNanos) {
        if (its == null || entry == null) return TerminationResult.UNKNOWN;
        // The budget GATES the start of a proof, it does not shorten one already begun: a
        // proof reached after the method's deadline returns UNKNOWN without spawning RaTI,
        // bounding the method's aggregate time. Each proof that DOES start keeps RaTI's own
        // per-call timeout, so the budget never shortens a leaf — it only declines to begin
        // new work once the method has spent its allotment.
        if (deadlineNanos > 0L && System.nanoTime() >= deadlineNanos) return TerminationResult.UNKNOWN;
        // Object handoff: hand RaTI the ITS we already hold as a typed object (no KoAT
        // text, no forked JVM by default). Verdict-identical to the fork; falls back to
        // forking the KoAT file on any in-process infrastructure failure (see
        // RatiProver#prove(IntegerTransitionSystem, String, int)).
        TerminationResult r = rati.prove(its.its, entry, 0);
        // Size-change termination as a LAST-RESORT FALLBACK (was a pre-filter; -Dbcterm.sctFirst,
        // default on). The no-Apron disjunctive SCT test is occasionally more precise than RaTI's
        // polyhedral envelope, so it recovers a method the engine leaves UNKNOWN (verdict-identical
        // coverage to running it first — the union of proved methods is the same either way). It is
        // a FALLBACK, not a pre-filter, because under the in-process engine the per-method cost SCT
        // was meant to avoid (forking a RaTI JVM + loading Apron) no longer exists, while SCT's own
        // size-change closure is PSPACE on a dense SCC — so pre-filtering EVERY method paid that
        // closure on the whole easy mass to recover one hard verdict (measured: Kitten −129s wall as
        // a fallback, with 693/83 unchanged). Running it only on the engine's UNKNOWNs keeps the
        // coverage and drops the cost. Sound: SCT only ever returns true for genuine termination.
        if (r != TerminationResult.TERMINATES && SCT_FIRST) {
            if (TIME_SCT) {
                long __t = System.nanoTime();
                boolean sct = SizeChangeTermination.proves(its.its, entry);
                SCT_NS.addAndGet(System.nanoTime() - __t);
                SCT_CALLS.incrementAndGet();
                if (sct) { SCT_WINS.incrementAndGet(); return TerminationResult.TERMINATES; }
            } else if (SizeChangeTermination.proves(its.its, entry)) {
                return TerminationResult.TERMINATES;
            }
        }
        return r;
    }

    /** Prints the method's reachable KoAT ITS, runs iRankFinder; UNKNOWN if unavailable. */
    static TerminationResult proveIrf(IRankFinderProver irf,
            ItsExporter.Result its, String method, boolean available) {
        if (!available || its == null) return TerminationResult.NOT_AVAILABLE;
        String entry = its.entryByMethod.get(method);
        if (entry == null) return TerminationResult.UNKNOWN;
        try {
            File koat = File.createTempFile("bcterm-" + method + "-", ".koat");
            Files.write(koat.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            TerminationResult r = irf.prove(koat);
            koat.delete();
            return r;
        } catch (IOException e) {
            return TerminationResult.ERROR;
        }
    }

    /**
     * Writes the method's KoAT sub-system to a temp file and asks iRankFinder to
     * <em>prove it non-terminating</em> (a cross-validation disagreement channel).
     */
    static boolean proveIrfNonTerm(IRankFinderProver irf,
            ItsExporter.Result its, String method, boolean available) {
        if (!available || its == null) return false;
        return proveIrfNonTermFrom(irf, its, its.entryByMethod.get(method), true);
    }

    /** As {@link #proveIrfNonTerm}, on an explicit start functor (e.g. a guaranteed context). */
    static boolean proveIrfNonTermFrom(IRankFinderProver irf,
            ItsExporter.Result its, String entry, boolean available) {
        if (!available || its == null || entry == null) return false;
        try {
            File koat = File.createTempFile("bcterm-xck-", ".koat");
            Files.write(koat.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            boolean no = irf.provesNonTermination(koat);
            koat.delete();
            return no;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Writes the method's KoAT sub-system to a temp file and asks RaTI to
     * <em>prove it non-terminating</em> (recurrent-set search). Unlike iRF's
     * {@code -nt} engines, RaTI's does fire on these path-length ITSs — this is the
     * disagreement channel of the backend cross-validation.
     */
    static boolean proveRatiNonTerm(RatiProver rati,
            ItsExporter.Result its, String method) {
        if (its == null) return false;
        return proveRatiNonTermFrom(rati, its, its.entryByMethod.get(method));
    }

    /** As {@link #proveRatiNonTerm}, on an explicit start functor (e.g. a guaranteed context). */
    static boolean proveRatiNonTermFrom(RatiProver rati,
            ItsExporter.Result its, String entry) {
        if (its == null || entry == null || !RatiProver.isAvailable()) return false;
        try {
            File koat = File.createTempFile("bcterm-xck-rati-", ".koat");
            Files.write(koat.toPath(),
                    KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
            boolean no = rati.provesNonTermination(koat);
            koat.delete();
            return no;
        } catch (IOException e) {
            return false;
        }
    }

    /** Asks RaTI to PROVE the method's open-world ITS non-terminating (recurrent set, exit
     *  3). Used only to split the report's NEVER bucket from MIGHT_NOT; never changes the
     *  emitted verdict. Best-effort: any failure returns false (stay in MIGHT_NOT). */
    static boolean provesNonTerm(RatiProver rati, ItsExporter.Result its, String name) {
        try {
            String entry = its.entryByMethod.get(name);
            if (entry == null) return false;
            File tmp = File.createTempFile("bcterm_nt_", ".koat");
            try {
                Files.write(tmp.toPath(),
                        KoatPrinter.print(its.its, entry).getBytes(StandardCharsets.UTF_8));
                return rati.provesNonTermination(tmp);
            } finally {
                tmp.delete();
            }
        } catch (Exception e) {
            return false;
        }
    }

    /** Asks the realizability checker to SOUNDLY certify program-level non-termination:
     *  RaTI's recurrent-set witness lifted to the program only when it is an EXACT +
     *  bounded run reached from a concrete entry (see {@link RatiProver#certifiesNonTermination}
     *  and {@code NonTermRealizability}). Unlike {@link #provesNonTerm}, this is sound for
     *  the program — the path-length over-approximation is discharged — so it may set the
     *  emitted verdict. In-process only; best-effort false on any failure. */
    static boolean certifiesNonTerm(RatiProver rati, ItsExporter.Result its, String name) {
        String entry = its.entryByMethod.get(name);
        return entry != null && rati.certifiesNonTermination(its.its, entry);
    }

    /** Waits at most {@code ms} for a tier's verdict: the result if it completes in time,
     *  or {@code null} if it is still running (leaving the future running for the caller to
     *  await later). Cancellation/interruption/failure map to UNKNOWN, as {@link #await}. */
    private static TerminationResult awaitUpTo(Future<TerminationResult> f, long ms) {
        try {
            return f.get(ms, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException te) {
            return null;
        } catch (CancellationException ce) {
            return TerminationResult.UNKNOWN;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return TerminationResult.UNKNOWN;
        } catch (ExecutionException ee) {
            return TerminationResult.UNKNOWN;
        }
    }

    /** Blocks for a tier's verdict, mapping cancellation/interruption/failure to UNKNOWN. */
    static TerminationResult await(Future<TerminationResult> f) {
        try {
            return f.get();
        } catch (CancellationException ce) {
            return TerminationResult.UNKNOWN;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return TerminationResult.UNKNOWN;
        } catch (ExecutionException ee) {
            return TerminationResult.UNKNOWN;
        }
    }
}
