package fr.univreunion.bcterm;

import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.RatiItsBridge;
import fr.univreunion.bcterm.solver.SizeChangeTermination;
import fr.univreunion.bcterm.solver.TerminationReport;
import fr.univreunion.rati.ranking.FarkasRanking;
import fr.univreunion.rati.ranking.ItsInvariants;
import fr.univreunion.rati.ranking.NonTermination;

/**
 * Pedagogical proof export ({@code -Dbcterm.proofExport=<method>}): one JSON
 * document describing a single method's termination proof. Additive and off
 * by default — it changes
 * no verdict, no report format and no CLI behaviour; when the flag is unset
 * the only cost is one {@code getProperty} read.
 *
 * <p>{@code =all} exports every analysable method instead, as a single
 * {@code bcterm-proofs/1} bundle ({@code <input>.proofs.json}) carrying
 * a clickable per-bucket index. One file rather than a directory, so that a
 * whole program's proofs travel as a single artefact. (A method literally
 * named {@code all} remains reachable by its qualified presentation name.)
 *
 * <p>The document carries the four artefacts a reader needs to follow the
 * analysis: (1) the method's reachable ITS sub-graph exactly as the prover
 * sees it (the {@link RatiItsBridge} object handoff, including the synthetic
 * {@code koat_init} entry), (2) the per-location invariants of the same
 * fixpoint the engine uses ({@link ItsInvariants}), (3) the ranking
 * certificate or recurrent-set witness as data ({@link
 * FarkasRanking#proveWithCertificate}), and (4) the verdict phrased with the
 * grouped report's own bucket vocabulary ({@link TerminationReport.Bucket}) —
 * never a new term for an existing concept.
 *
 * <p>Proof fidelity over coverage: the export re-proves the method through the
 * unconditional tier and, on UNKNOWN, the closed-world guaranteed-context
 * tier, the acyclic-input specialisations, the numeric closed-world tier and
 * the SCT last-resort fallback — the same precedence as the verdict loop,
 * minus only the KoAT control-flow-refinement bound of the
 * {@code --report --complexity} path (a method proved only by that is exported
 * as MIGHT_NOT with a note saying so). Nothing shown is approximated for
 * display: the graph is the exact proved sub-system, and a NONTERMINATES
 * witness is only reported from the exact (unprojected) ITS.
 */
final class ProofExporter {

    private ProofExporter() {}

    /** Runs the export when {@code -Dbcterm.proofExport} is set; inert otherwise. */
    static void exportIfRequested(Program program, ItsExporter.Result its, File classFile) {
        String selector = System.getProperty("bcterm.proofExport");
        if (selector == null || selector.isEmpty()) return;
        if (its == null) {
            System.err.println("[BCTerm] proofExport needs the ITS pipeline; it is not "
                    + "available on this backend selection");
            return;
        }
        if ("all".equals(selector)) {
            exportAll(program, its, classFile);
            return;
        }
        Method m = resolve(program, selector);
        if (m == null) {
            System.err.println("[BCTerm] proofExport: no analysable method named '"
                    + selector + "'");
            return;
        }
        String entry = its.entryByMethod.get(m.presentationName());
        if (entry == null) {
            System.err.println("[BCTerm] proofExport: no ITS entry for " + m.displayName());
            return;
        }
        String json = build(program, its, m, entry);
        write(outputFile(classFile, ".proof.json"), json, "proof export written to: ");
    }

    /** The {@code =all} bundle: every analysable method with an ITS entry, in a
     *  stable (presentation-name) order, each re-proved through the same tier
     *  cascade as the single-method export. A method whose proof pass fails is
     *  skipped with a stderr note rather than sinking the whole bundle. */
    private static void exportAll(Program program, ItsExporter.Result its, File classFile) {
        List<Method> methods = new ArrayList<Method>();
        for (Method m : program.getMethods().values()) {
            if (m.isUnsupported()) continue;
            if (its.entryByMethod.get(m.presentationName()) == null) continue;
            methods.add(m);
        }
        methods.sort(java.util.Comparator.comparing(Method::presentationName));
        StringBuilder sb = new StringBuilder();
        sb.append("{\n\"schema\": \"bcterm-proofs/1\",\n\"program\": ")
                .append(Json.quote(program.getName())).append(",\n\"proofs\": [\n");
        int n = 0;
        for (Method m : methods) {
            String doc;
            try {
                doc = build(program, its, m, its.entryByMethod.get(m.presentationName()));
            } catch (LinkageError | RuntimeException e) {
                System.err.println("[BCTerm] proofExport: skipping " + m.displayName()
                        + " (" + e + ")");
                continue;
            }
            if (n++ > 0) sb.append(",\n");
            sb.append(doc.trim());
        }
        sb.append("\n]\n}\n");
        write(outputFile(classFile, ".proofs.json"),
                sb.toString(), "proof bundle (" + n + " methods) written to: ");
    }

    private static void write(File out, String json, String doneMsg) {
        try {
            Files.write(out.toPath(), json.getBytes(StandardCharsets.UTF_8));
            System.out.println("[BCTerm] " + doneMsg + out.getAbsolutePath());
        } catch (IOException e) {
            System.err.println("[BCTerm] proofExport: could not write " + out + ": "
                    + e.getMessage());
        }
    }

    /** The method to export: exact simple-name match first (the CLI's method-filter
     *  convention), then exact presentation-name match for a qualified selector. */
    private static Method resolve(Program program, String selector) {
        Method byName = null;
        for (Method m : program.getMethods().values()) {
            if (m.isUnsupported()) continue;
            if (m.presentationName().equals(selector)) return m;
            if (byName == null && m.getName().equals(selector)) byName = m;
        }
        return byName;
    }

    private static File outputFile(File classFile, String suffix) {
        String override = System.getProperty("bcterm.proofExportOut");
        if (override != null && !override.isEmpty()) return new File(override);
        String name = classFile.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        return new File(classFile.getParentFile(), base + suffix);
    }

    // ---- proof -----------------------------------------------------------

    /** One tier's outcome: the sub-system it ran on and what it found there. */
    private static final class Tier {
        final fr.univreunion.rati.its.IntegerTransitionSystem rIts;
        final FarkasRanking.Certificate cert;   // null when the engine could not load
        final boolean sct;                      // proved by the SCT fallback instead
        Tier(fr.univreunion.rati.its.IntegerTransitionSystem rIts,
                FarkasRanking.Certificate cert, boolean sct) {
            this.rIts = rIts;
            this.cert = cert;
            this.sct = sct;
        }
        boolean terminates() {
            return sct || (cert != null && cert.verdict == FarkasRanking.Verdict.TERMINATES);
        }
    }

    /** Proves the sub-system reachable from {@code entry} with the same leaf the
     *  verdict loop uses: the Farkas/ADFG certificate pass, then the SCT fallback on
     *  an UNKNOWN (mirroring {@link RankingCascade#proveRatiFrom}'s precedence). */
    private static Tier proveFrom(ItsExporter.Result its, String entry, List<String> notes) {
        fr.univreunion.rati.its.IntegerTransitionSystem rIts =
                RatiItsBridge.toRati(its.its, entry);
        FarkasRanking.Certificate cert = null;
        try {
            // forceEager, exactly as the CPF-export path: a lazy pass can settle for the
            // loop-summary MΦRF fallback, whose merged transitions carry no displayable
            // per-location components. Eager invariants let the DIRECT synthesis (ADFG
            // rounds / MphiCert phases) succeed, so the export has something to carry.
            cert = FarkasRanking.proveWithCertificate(rIts, RatiItsBridge.INIT, true);
        } catch (LinkageError e) {
            notes.add("ranking engine unavailable (Apron native library not loaded); "
                    + "graph exported without a certificate");
        } catch (RuntimeException e) {
            notes.add("ranking engine failed (" + e + "); graph exported without a certificate");
        }
        boolean sct = false;
        if ((cert == null || cert.verdict == FarkasRanking.Verdict.UNKNOWN)
                && !"false".equals(System.getProperty("bcterm.sctFirst"))
                && SizeChangeTermination.proves(its.its, entry)) {
            sct = true;
        }
        return new Tier(rIts, cert, sct);
    }

    private static String build(Program program, ItsExporter.Result its, Method m,
            String defaultEntry) {
        List<String> notes = new ArrayList<String>();

        // The verdict loop's tier precedence, reproduced: tier 1 the open-world default
        // entry, tier 2 the closed-world guaranteed context, tier 3 the acyclic-input
        // specialisations. A proven recurrent set is reported only once every
        // termination tier has failed — exactly when the CLI's NEVER probe runs.
        Tier tier = proveFrom(its, defaultEntry, notes);
        String provedEntry = defaultEntry;
        String entryKind = "default";
        TerminationReport.Bucket bucket = null;
        String precondition = null;

        if (tier.terminates()) {
            bucket = TerminationReport.Bucket.ALWAYS;
        } else {
            String guaranteedEntry = its.guaranteedEntryByMethod.get(m.presentationName());
            Tier guaranteed = guaranteedEntry != null
                    ? proveFrom(its, guaranteedEntry, notes) : null;
            if (guaranteed != null && guaranteed.terminates()) {
                bucket = TerminationReport.Bucket.CLOSED_WORLD;
                tier = guaranteed;
                provedEntry = guaranteedEntry;
                entryKind = "guaranteed";
                precondition = ReportAssembler.structuralPrecondition(guaranteedEntry, m);
            } else {
                String prefix = defaultEntry + "__";
                for (fr.univreunion.bcterm.its.ItsLocation l : its.its.locations()) {
                    if (!l.name().startsWith(prefix)) continue;
                    Tier spec = proveFrom(its, l.name(), notes);
                    if (!spec.terminates()) continue;
                    // Proof-demanded precondition, not checked at the call sites — the
                    // report's PRECONDITION bucket, not CLOSED_WORLD.
                    bucket = TerminationReport.Bucket.PRECONDITION;
                    tier = spec;
                    provedEntry = l.name();
                    entryKind = "acyclic";
                    precondition = ReportAssembler.structuralPrecondition(l.name(), m);
                    if (precondition == null) precondition = "acyclic inputs";
                    break;
                }
            }
        }
        // Tier 4 — the closed-world numeric tier the default cascade also runs (see
        // VerdictLoop; kill-switch bcterm.numericClosedWorld): RaTI ranks the guarded
        // entry carrying the convex hull of the method's in-program call-site inputs.
        // attachNumericPreconditions is idempotent, so this reuses the entry the verdict
        // loop already attached instead of adding a duplicate.
        if (bucket == null
                && !"false".equals(System.getProperty("bcterm.numericClosedWorld", "true"))) {
            ItsExporter.NumericEntry ne =
                    ItsExporter.attachNumericPreconditions(its).get(m.presentationName());
            if (ne != null) {
                Tier numeric = proveFrom(its, ne.functor, notes);
                if (numeric.terminates()) {
                    bucket = TerminationReport.Bucket.CLOSED_WORLD;
                    tier = numeric;
                    provedEntry = ne.functor;
                    entryKind = "numeric";
                    precondition = ReportAssembler.numericPrecondLabel(m,
                            ne.boxConstraints != null && !ne.boxConstraints.isEmpty()
                                    ? ne.boxConstraints : ne.liConstraints);
                    if (precondition == null) precondition = "callers' input domain";
                }
            }
        }
        if (bucket == null) {
            if (tier.cert != null
                    && tier.cert.verdict == FarkasRanking.Verdict.NONTERMINATES) {
                // Sound here: the witness comes from the exact (unprojected) open-world
                // sub-system, exactly the report's NEVER-probe condition.
                bucket = TerminationReport.Bucket.NEVER;
            } else {
                bucket = TerminationReport.Bucket.MIGHT_NOT;
                notes.add("the --report --complexity cascade additionally tries a KoAT "
                        + "control-flow-refinement bound on the numeric closed-world "
                        + "entry, so that verdict may be stronger");
            }
        }

        // Invariants of the fixpoint the engine itself uses, over the proved sub-system.
        Map<String, List<fr.univreunion.rati.its.ItsLinearConstraint>> invariants = null;
        try {
            Set<String> reachable = new LinkedHashSet<String>();
            for (fr.univreunion.rati.its.ItsLocation l : tier.rIts.locations())
                reachable.add(l.name());
            invariants = ItsInvariants.compute(tier.rIts, RatiItsBridge.INIT, reachable);
        } catch (LinkageError | RuntimeException e) {
            notes.add("per-location invariants unavailable (" + e.getClass().getSimpleName()
                    + "; the invariant fixpoint has a deterministic work budget)");
        }

        return render(program, m, its, bucket, precondition, provedEntry, entryKind,
                tier, invariants, notes);
    }

    // ---- JSON ------------------------------------------------------------

    private static String render(Program program, Method m, ItsExporter.Result its,
            TerminationReport.Bucket bucket, String precondition, String provedEntry,
            String entryKind, Tier tier,
            Map<String, List<fr.univreunion.rati.its.ItsLinearConstraint>> invariants,
            List<String> notes) {
        List<fr.univreunion.rati.its.ItsTransition> transitions = tier.rIts.transitions();

        Json j = new Json();
        j.open('{');
        j.field("schema").str("bcterm-proof/1").sep();
        j.field("program").str(program.getName()).sep();
        j.field("method");
        j.open('{');
        j.field("name").str(m.getName()).sep();
        j.field("presentation").str(m.presentationName()).sep();
        j.field("signature").str(m.displayName());
        j.close('}').sep();

        j.field("verdict");
        j.open('{');
        j.field("bucket").str(bucket.name()).sep();
        j.field("header").str(bucketHeader(bucket)).sep();
        j.field("text").str(verdictText(program, m, bucket, precondition)).sep();
        j.field("precondition").strOrNull(precondition);
        j.close('}').sep();

        j.field("entry");
        j.open('{');
        j.field("init").str(RatiItsBridge.INIT).sep();
        j.field("start").str(provedEntry).sep();
        j.field("kind").str(entryKind);
        j.close('}').sep();

        j.field("graph");
        j.open('{');
        j.field("locations");
        j.open('[');
        boolean first = true;
        for (fr.univreunion.rati.its.ItsLocation l : tier.rIts.locations()) {
            if (!first) j.sep();
            first = false;
            j.open('{');
            j.field("name").str(l.name()).sep();
            j.field("vars");
            j.strings(l.variables());
            j.close('}');
        }
        j.close(']').sep();
        j.field("transitions");
        j.open('[');
        for (int i = 0; i < transitions.size(); i++) {
            fr.univreunion.rati.its.ItsTransition t = transitions.get(i);
            if (i > 0) j.sep();
            j.open('{');
            j.field("index").raw(Integer.toString(i)).sep();
            j.field("source").str(t.source().name()).sep();
            j.field("target").str(t.target().name()).sep();
            j.field("guard");
            List<String> guard = new ArrayList<String>();
            for (fr.univreunion.rati.its.ItsLinearConstraint c : t.constraints())
                guard.add(c.toString());
            j.strings(guard).sep();
            j.field("updates");
            j.open('[');
            List<String> tvars = t.target().variables();
            for (int u = 0; u < t.updates().size(); u++) {
                if (u > 0) j.sep();
                j.open('{');
                j.field("var").str(u < tvars.size() ? tvars.get(u) : ("#" + u)).sep();
                j.field("expr").str(t.updates().get(u).toString());
                j.close('}');
            }
            j.close(']').sep();
            j.field("supported").raw(Boolean.toString(t.isSupported()));
            j.close('}');
        }
        j.close(']');
        j.close('}').sep();

        j.field("invariants");
        if (invariants == null) {
            j.raw("null");
        } else {
            j.open('{');
            first = true;
            for (Map.Entry<String, List<fr.univreunion.rati.its.ItsLinearConstraint>> e
                    : invariants.entrySet()) {
                if (!first) j.sep();
                first = false;
                List<String> cs = new ArrayList<String>();
                for (fr.univreunion.rati.its.ItsLinearConstraint c : e.getValue())
                    cs.add(c.toString());
                j.field(e.getKey());
                j.strings(cs);
            }
            j.close('}');
        }
        j.sep();

        j.field("certificate");
        renderCertificate(j, tier, transitions);
        j.sep();

        j.field("notes");
        j.strings(notes);
        j.close('}');
        return j.toString() + "\n";
    }

    private static void renderCertificate(Json j, Tier tier,
            List<fr.univreunion.rati.its.ItsTransition> transitions) {
        if (tier.sct) {
            j.open('{');
            j.field("kind").str("sizeChange").sep();
            j.field("note").str("proved by the size-change termination fallback (no "
                    + "idempotent self-graph lacks an in-situ strict thread); this "
                    + "technique carries no per-location ranking function to display");
            j.close('}');
            return;
        }
        FarkasRanking.Certificate cert = tier.cert;
        if (cert == null) {
            j.raw("null");
            return;
        }
        if (cert.verdict == FarkasRanking.Verdict.NONTERMINATES && cert.nonTermination != null) {
            NonTermination.Witness w = cert.nonTermination;
            j.open('{');
            j.field("kind").str("nonTermination").sep();
            j.field("location").str(w.location).sep();
            j.field("recurrentSet").strings(w.recurrentSet).sep();
            j.field("cycle").transitionRefs(w.cycle, transitions).sep();
            j.field("path").transitionRefs(w.path, transitions).sep();
            j.field("loopStep").strings(w.loopStep).sep();
            j.field("entryState").state(w.entryState).sep();
            j.field("headState").state(w.headState);
            j.close('}');
            return;
        }
        if (cert.verdict != FarkasRanking.Verdict.TERMINATES) {
            j.raw("null");
            return;
        }
        j.open('{');
        j.field("kind").str("ranking").sep();
        if (cert.sccs.isEmpty()) {
            j.field("note").str("no non-trivial SCC (acyclic — trivially terminating)").sep();
        }
        j.field("sccs");
        j.open('[');
        for (int s = 0; s < cert.sccs.size(); s++) {
            FarkasRanking.SccProof scc = cert.sccs.get(s);
            if (s > 0) j.sep();
            j.open('{');
            j.field("locations").strings(scc.locations).sep();
            j.field("technique").str(scc.method).sep();
            j.field("rounds");
            j.open('[');
            for (int r = 0; r < scc.rounds.size(); r++) {
                if (r > 0) j.sep();
                j.open('{');
                j.field("components");
                j.open('[');
                boolean first = true;
                for (Map.Entry<String, String> e : scc.rounds.get(r).entrySet()) {
                    if (!first) j.sep();
                    first = false;
                    j.open('{');
                    j.field("location").str(e.getKey()).sep();
                    j.field("rho").str(e.getValue());
                    j.close('}');
                }
                j.close(']');
                // The transitions this round strictly orients — populated only on the
                // direct ADFG path (see SccProof.cpfRounds); records which edges
                // each lexicographic component peels.
                if (r < scc.cpfRounds.size()) {
                    j.sep();
                    j.field("removedTransitions");
                    j.open('[');
                    boolean f2 = true;
                    for (fr.univreunion.rati.its.ItsTransition t
                            : scc.cpfRounds.get(r).removed) {
                        int idx = indexOfIdentity(transitions, t);
                        if (idx < 0) continue;
                        if (!f2) j.sep();
                        f2 = false;
                        j.raw(Integer.toString(idx));
                    }
                    j.close(']');
                }
                j.close('}');
            }
            j.close(']');
            // The surfaced multiphase (MΦRF) components ⟨f_1,…,f_d⟩, when this SCC was
            // proved by the direct synthesis: per phase, the affine f_i at each location
            // (rendered from the integer-scaled coefficients aligned to its formals).
            if (scc.multiphase != null) {
                j.sep();
                j.field("multiphase");
                j.open('{');
                j.field("depth").raw(Integer.toString(scc.multiphase.depth)).sep();
                j.field("phases");
                j.open('[');
                for (int p = 0; p < scc.multiphase.phase.size(); p++) {
                    if (p > 0) j.sep();
                    j.open('[');
                    boolean f3 = true;
                    for (Map.Entry<String, long[]> e : scc.multiphase.phase.get(p).entrySet()) {
                        if (!f3) j.sep();
                        f3 = false;
                        fr.univreunion.rati.its.ItsLocation loc = tier.rIts.location(e.getKey());
                        j.open('{');
                        j.field("location").str(e.getKey()).sep();
                        j.field("f").str(affine(e.getValue(),
                                loc != null ? loc.variables() : java.util.Collections.<String>emptyList()));
                        j.close('}');
                    }
                    j.close(']');
                }
                j.close(']');
                j.close('}');
            }
            j.close('}');
        }
        j.close(']');
        j.close('}');
    }

    /** Renders {@code [c_0,…,c_{n−1}, constant]} over {@code vars} as an affine expression,
     *  in {@code ItsLinearExpression.toString}'s style ({@code 2*A - B + 3}). */
    private static String affine(long[] coeffs, List<String> vars) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < coeffs.length; i++) {
            long c = coeffs[i];
            if (c == 0 && !(i == coeffs.length - 1 && sb.length() == 0)) continue;
            boolean constant = i >= vars.size();
            long mag = Math.abs(c);
            if (sb.length() == 0) { if (c < 0) sb.append('-'); }
            else sb.append(c < 0 ? " - " : " + ");
            if (constant) sb.append(mag);
            else if (mag == 1) sb.append(vars.get(i));
            else sb.append(mag).append('*').append(vars.get(i));
        }
        return sb.length() == 0 ? "0" : sb.toString();
    }

    private static int indexOfIdentity(List<fr.univreunion.rati.its.ItsTransition> ts,
            fr.univreunion.rati.its.ItsTransition t) {
        for (int i = 0; i < ts.size(); i++) if (ts.get(i) == t) return i;
        return -1;
    }

    /** The grouped report's own bucket phrasing (see {@link TerminationReport.Bucket}). */
    private static String bucketHeader(TerminationReport.Bucket b) {
        switch (b) {
            case ALWAYS:       return "terminates";
            case CLOSED_WORLD: return "terminates as called in this program";
            case PRECONDITION: return "terminates under an unverified precondition";
            case MIGHT_NOT:    return "might not terminate, unproven";
            default:           return "non-terminating, proven";
        }
    }

    /** A plain-language verdict sentence, in the report's vocabulary. */
    private static String verdictText(Program program, Method m,
            TerminationReport.Bucket bucket, String precondition) {
        switch (bucket) {
            case ALWAYS:
                return "This method terminates for every input (open-world, unconditional).";
            case CLOSED_WORLD:
                return "This method terminates as this program calls it"
                        + (precondition != null
                                ? " — every call site satisfies: " + precondition : "")
                        + "; that is not a guarantee for an arbitrary caller.";
            case PRECONDITION:
                return "This method terminates under a precondition its proof needs"
                        + (precondition != null ? " — requires " + precondition : "")
                        + "; the call sites are not checked against it, and a call that "
                        + "does not establish it is not covered.";
            case NEVER:
                return "This method is proven to HAVE a non-terminating run (a verified "
                        + "recurrent set) — it can diverge for some input, not necessarily "
                        + "for every input.";
            default:
                String reason = ExternalCallAdvisor.scan(m, program).unknownReason();
                return "Not proven to terminate (UNKNOWN: no ranking function found — a "
                        + "sound over-approximation, not a proof of divergence)"
                        + (reason != null ? "; " + reason : ".");
        }
    }

    /**
     * Minimal dependency-free JSON writer (the report's {@code formatJson} style,
     * with indentation): explicit {@code open}/{@code close}/{@code sep} calls, the
     * caller supplies the structure.
     */
    private static final class Json {
        private final StringBuilder sb = new StringBuilder();
        private int depth;
        private boolean afterField;

        Json field(String name) {
            indent();
            sb.append(quote(name)).append(": ");
            afterField = true;
            return this;
        }

        Json open(char c) {
            indent();
            sb.append(c);
            depth++;
            return this;
        }

        Json close(char c) {
            depth--;
            sb.append('\n');
            pad();
            sb.append(c);
            return this;
        }

        Json sep() { sb.append(','); return this; }

        Json str(String s) { indent(); sb.append(quote(s)); return this; }

        Json strOrNull(String s) { return s == null ? raw("null") : str(s); }

        Json raw(String s) { indent(); sb.append(s); return this; }

        Json strings(List<String> ss) {
            open('[');
            for (int i = 0; i < ss.size(); i++) {
                if (i > 0) sep();
                str(ss.get(i));
            }
            close(']');
            return this;
        }

        /** A witness edge list as {@code {index, edge}} pairs: the index resolves the
         *  transition in the exported graph (same objects), the string is readable. */
        Json transitionRefs(List<fr.univreunion.rati.its.ItsTransition> ts,
                List<fr.univreunion.rati.its.ItsTransition> all) {
            open('[');
            for (int i = 0; i < ts.size(); i++) {
                if (i > 0) sep();
                fr.univreunion.rati.its.ItsTransition t = ts.get(i);
                open('{');
                field("index").raw(Integer.toString(indexOfIdentity(all, t))).sep();
                field("edge").str(t.source().name() + " -> " + t.target().name());
                close('}');
            }
            close(']');
            return this;
        }

        Json state(Map<String, BigInteger> state) {
            open('{');
            boolean first = true;
            for (Map.Entry<String, BigInteger> e : state.entrySet()) {
                if (!first) sep();
                first = false;
                field(e.getKey()).str(e.getValue().toString());
            }
            close('}');
            return this;
        }

        private void indent() {
            if (afterField) { afterField = false; return; }
            if (sb.length() > 0) sb.append('\n');
            pad();
        }

        private void pad() { for (int i = 0; i < depth; i++) sb.append("  "); }

        private static String quote(String s) {
            StringBuilder b = new StringBuilder(s.length() + 2).append('"');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"':  b.append("\\\""); break;
                    case '\\': b.append("\\\\"); break;
                    case '\n': b.append("\\n");  break;
                    case '\r': b.append("\\r");  break;
                    case '\t': b.append("\\t");  break;
                    default:
                        if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                        else b.append(c);
                }
            }
            return b.append('"').toString();
        }

        @Override
        public String toString() { return sb.toString(); }
    }
}
