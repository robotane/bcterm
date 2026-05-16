package fr.univreunion.bcterm;

import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.clp.ItsExporter;
import fr.univreunion.bcterm.its.ItsLocation;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;
import fr.univreunion.bcterm.solver.ComplexityResult;
import fr.univreunion.bcterm.solver.KoatProver;
import fr.univreunion.bcterm.solver.TerminationReport;
import fr.univreunion.bcterm.solver.TerminationResult;

/**
 * Assembles the grouped end-of-run termination report ({@code -Dbcterm.report}),
 * extracted from {@link Main} (SMELL-01): sorts each method's verdict into a
 * {@link TerminationReport.Bucket}, renders the closed-world / acyclic-input
 * preconditions and optional KoAT bounds into the notes, and resolves the
 * NEVER / MIGHT_NOT cause notes ({@code [introduces]} / {@code [inherits from X]})
 * from the whole-program call graph. Pure presentation — nothing here changes a
 * verdict, and none of it runs unless the report is requested.
 */
final class ReportAssembler {

    private ReportAssembler() {}

    /** One method's report-relevant verdict, collected DURING the verdict loop. The note
     *  for the ALWAYS / CLOSED_WORLD / unsupported cases is final here; the NEVER and
     *  MIGHT_NOT notes are resolved AFTER the loop ({@link #buildReportEntries}), because
     *  "inherits from X" needs the whole-program call graph and every method's verdict,
     *  which are not all known while the loop is still running (the proof order is not
     *  guaranteed callees-first when {@code -Dbcterm.bottomUpSummary} is off). */
    static final class ReportFact {
        final Method method;
        final TerminationReport.Bucket bucket;
        final String note;   // final note, or null when resolved post-loop (NEVER / MIGHT_NOT)
        ReportFact(Method method, TerminationReport.Bucket bucket, String note) {
            this.method = method; this.bucket = bucket; this.note = note;
        }
    }

    /** Sorts one method's verdict into a report bucket. A TERMINATES verdict is bucketed
     *  by its {@link ProofKind}; an UNKNOWN one is probed for proven non-termination
     *  (NEVER) versus merely-unproven (MIGHT_NOT). The NEVER/MIGHT_NOT note is left null
     *  here and filled in by {@link #buildReportEntries}. Pure presentation — it changes
     *  no verdict and runs only under {@code -Dbcterm.report}. */
    static ReportFact classifyForReport(Method m, TerminationResult result,
            ProofKind kind, boolean nonTerm, ItsExporter.Result its, String proofDetail,
            KoatProver koat, ItsExporter.NumericEntry numericWin, ComplexityResult numericBound) {
        if (result == TerminationResult.TERMINATES) {
            // Optional worst-case complexity class ("O(n)"), appended to the note when
            // --complexity accompanies -Dbcterm.report and KoAT proves a finite bound. A
            // numeric closed-world win already carries its (CFR) bound — reuse it directly.
            String bigO = numericWin != null
                    ? (numericBound != null && numericBound.isFinite() ? numericBound.bigO() : null)
                    : reportBigO(koat, its, m, kind, proofDetail);
            if (kind == ProofKind.CLOSED_WORLD) {
                // The closed-world precondition combines the structural guaranteed context (which
                // arguments the callers keep acyclic / disjoint, decoded from the start functor)
                // and, for a Plan A win, the NUMERIC precondition (the call-site path-length hull,
                // e.g. n >= 5). Either may be absent; the generic phrasing is the last resort.
                String structPre = structuralPrecondition(its.guaranteedEntryByMethod.get(m.presentationName()), m);
                // Prefer the per-variable bounding box ("step >= 1, i = 0, n <= 100") over the
                // exact affine hull ("n + 50*step - 150 = 0") — same fact for the reader (box ⊇
                // hull, sound as "bounded by callers"), but one exploitable bound per argument.
                // Fall back to the exact hull when the box is empty (⊤ on every input).
                String numPre = numericWin != null
                        ? numericPrecondLabel(m, numericWin.boxConstraints != null
                                && !numericWin.boxConstraints.isEmpty()
                                ? numericWin.boxConstraints : numericWin.liConstraints)
                        : null;
                String pre = joinPreconditions(structPre, numPre);
                // A numeric win WITHOUT a finite bound (numericBound null) is a termination-only
                // proof: the callers' input domain makes the loop rank, but the cost is unbounded
                // there (e.g. subtractive gcd for a>=1,b>=1). Phrase it as a bare precondition —
                // "requires <pre>", parallel to the structural acyclic case — never "bounded by",
                // which would falsely imply a finite cost. A finite bound keeps "bounded by callers".
                boolean numericTerminationOnly =
                        numericWin != null && (numericBound == null || !numericBound.isFinite());
                String head = numericTerminationOnly
                        ? (pre != null ? "requires " + pre : "requires callers' domain")
                        : (pre != null ? "bounded by callers: " + pre : "bounded by callers");
                return new ReportFact(m, TerminationReport.Bucket.CLOSED_WORLD,
                        withBigO(head, bigO));
            }
            if (kind == ProofKind.ACYCLIC_INPUTS) {
                // Unlike the closed-world tiers above, this precondition comes from the
                // PROOF (the acyclic entry specialisation), not from the call sites — a
                // call in this program may violate it. Hence the separate bucket.
                String pre = structuralPrecondition(proofDetail, m);
                return new ReportFact(m, TerminationReport.Bucket.PRECONDITION,
                        withBigO(pre != null ? "requires " + pre : "acyclic inputs", bigO));
            }
            return new ReportFact(m, TerminationReport.Bucket.ALWAYS, bigO);
        }
        return new ReportFact(m,
                nonTerm ? TerminationReport.Bucket.NEVER : TerminationReport.Bucket.MIGHT_NOT, null);
    }

    /** The asymptotic complexity class ({@code "O(n)"}) for a TERMINATING method, rendered
     *  into its report note, or null when complexity is off ({@code koat == null}), KoAT
     *  proves no finite bound, or there is no entry. The entry chosen matches the proof:
     *  the guaranteed/acyclic start functor for a conditional proof (the one actually
     *  bounded), the open-world entry otherwise. */
    static String reportBigO(KoatProver koat, ItsExporter.Result its,
            Method m, ProofKind kind, String proofDetail) {
        if (koat == null) return null;
        String name = m.presentationName();
        String entry;
        if (kind == ProofKind.CLOSED_WORLD) {
            entry = its.guaranteedEntryByMethod.get(name);
            if (entry == null) entry = its.entryByMethod.get(name);
        } else if (kind == ProofKind.ACYCLIC_INPUTS) {
            entry = proofDetail != null ? proofDetail : its.entryByMethod.get(name);
        } else {
            entry = its.entryByMethod.get(name);
        }
        ComplexityResult c = KoatBounds.complexityForEntry(koat, its, entry);
        return c.isFinite() ? c.bigO() : null;
    }

    /** Appends the asymptotic complexity class to a precondition note ({@code "… ; O(n)"}),
     *  or returns the note unchanged when no bound was proved. */
    private static String withBigO(String note, String bigO) {
        return bigO == null ? note : note + "; " + bigO;
    }

    /** Decodes the {@code ClpPlContext} suffix baked into an ITS start functor
     *  ({@code …__nc_l0__sj_0_1}) into a human-readable precondition: which argument locals
     *  the proof assumed acyclic and which pairs disjoint, rendered via {@link #argLabel}
     *  ({@code this} for an instance method's receiver, {@code arg0…} for the formals).
     *  Returns e.g. {@code "this acyclic; this,arg0 disjoint"}, or null when the functor
     *  carries no such suffix (an unconditional / unrefined context). */
    static String structuralPrecondition(String functor, Method m) {
        if (functor == null) return null;
        int nc = functor.indexOf("__nc");
        int sj = functor.indexOf("__sj");
        int start = nc < 0 ? sj : (sj < 0 ? nc : Math.min(nc, sj));
        if (start < 0) return null;
        // Acyclicity/disjointness are meaningful only for REFERENCE inputs; the guaranteed
        // context marks primitive (int) slots non-cyclic/disjoint vacuously, so filter those
        // out — "arg0 acyclic" reads as a real constraint when arg0 is in fact an int.
        java.util.Set<Integer> refs = new java.util.HashSet<Integer>(
                fr.univreunion.bcterm.clp.ClpPlExporter.referenceInputLocals(m));
        java.util.List<String> parts = new java.util.ArrayList<String>();
        for (String seg : functor.substring(start).split("__")) {
            if (seg.startsWith("nc")) {
                java.util.List<String> args = new java.util.ArrayList<String>();
                for (String tok : seg.substring(2).split("_l"))
                    if (!tok.isEmpty() && refs.contains(Integer.valueOf(Integer.parseInt(tok))))
                        args.add(argLabel(m, Integer.parseInt(tok)));
                if (!args.isEmpty()) parts.add(String.join(", ", args) + " acyclic");
            } else if (seg.startsWith("sj")) {
                String[] nums = seg.substring(2).split("_");
                java.util.List<String> idx = new java.util.ArrayList<String>();
                for (String n : nums) if (!n.isEmpty()) idx.add(n);
                for (int i = 0; i + 1 < idx.size(); i += 2) {
                    int a = Integer.parseInt(idx.get(i)), b = Integer.parseInt(idx.get(i + 1));
                    if (refs.contains(Integer.valueOf(a)) && refs.contains(Integer.valueOf(b)))
                        parts.add(argLabel(m, a) + "," + argLabel(m, b) + " disjoint");
                }
            }
        }
        return parts.isEmpty() ? null : String.join("; ", parts);
    }

    /** Labels argument local {@code i} of a method for the report. The receiver (local 0 of an
     *  instance method) is {@code this}; its remaining locals are the formal parameters, numbered
     *  from {@code arg0}. A static method — or one whose access flags are unknown, so we cannot
     *  tell — has no receiver, so local {@code i} is simply {@code arg<i>} (positional by slot). */
    private static String argLabel(int local, boolean instanceMethod) {
        if (!instanceMethod) return "arg" + local;
        return local == 0 ? "this" : "arg" + (local - 1);
    }

    /** As {@link #argLabel(int, boolean)}, but prefers the method's SOURCE parameter name
     *  when one is available (a {@code -g}/{@code -parameters} class read under
     *  {@code -Dbcterm.report}) — so a precondition reads {@code n >= 1} rather than the
     *  positional {@code arg0 >= 1}. Falls back to the positional label otherwise. */
    private static String argLabel(Method m, int local) {
        String src = m.paramName(local);
        if (src != null) return src;
        boolean instance = m.getAccessFlags() >= 0 && !m.isStatic();
        return argLabel(local, instance);
    }

    /** Joins a structural and a numeric precondition into one note ({@code "a; b"}), dropping
     *  whichever is absent; null when both are. */
    private static String joinPreconditions(String structural, String numeric) {
        boolean s = structural != null && !structural.isEmpty();
        boolean n = numeric != null && !numeric.isEmpty();
        if (s && n) return structural + "; " + numeric;
        if (s) return structural;
        return n ? numeric : null;
    }

    /** Renders a Plan A numeric precondition (the {@code LI*}-form call-site hull constraints)
     *  with the method's argument labels — so {@code "LI0 - 5 >= 0"} reads {@code "n >= 5"}
     *  ({@code n} the source name when available, else {@code arg0}). Each constraint is
     *  normalised to {@code <name> <op> <value>} for the common single-argument bound; a
     *  multi-term constraint keeps its affine form with the names substituted.
     *  Package-private: the proof exporter renders the same precondition. */
    static String numericPrecondLabel(Method m, java.util.List<String> liForm) {
        if (liForm == null || liForm.isEmpty()) return null;
        java.util.List<String> parts = new java.util.ArrayList<String>();
        for (String c : liForm) parts.add(substituteLiLabels(prettifyAffine(c), m));
        return parts.isEmpty() ? null : String.join(", ", parts);
    }

    /** Normalises the common single-variable affine constraints PolyToClp emits into a natural
     *  {@code VAR op value} form (still over {@code LIk}); returns the input unchanged otherwise. */
    private static String prettifyAffine(String s) {
        java.util.regex.Matcher mm;
        mm = java.util.regex.Pattern.compile("^(LI\\d+) - (\\d+) >= 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " >= " + mm.group(2);
        mm = java.util.regex.Pattern.compile("^(LI\\d+) - (\\d+) <= 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " <= " + mm.group(2);
        mm = java.util.regex.Pattern.compile("^-(LI\\d+) \\+ (\\d+) >= 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " <= " + mm.group(2);
        mm = java.util.regex.Pattern.compile("^(LI\\d+) - (\\d+) > 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " > " + mm.group(2);
        mm = java.util.regex.Pattern.compile("^-(LI\\d+) \\+ (\\d+) > 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " < " + mm.group(2);
        mm = java.util.regex.Pattern.compile("^(LI\\d+) - (\\d+) = 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " = " + mm.group(2);
        mm = java.util.regex.Pattern.compile("^(LI\\d+) \\+ (\\d+) = 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " = -" + mm.group(2);
        mm = java.util.regex.Pattern.compile("^(LI\\d+) (>=|>|=) 0$").matcher(s);
        if (mm.matches()) return mm.group(1) + " " + mm.group(2) + " 0";
        return s;
    }

    /** Replaces each {@code LIk} token with its argument label ({@code this}/source name/{@code argN}). */
    private static String substituteLiLabels(String s, Method m) {
        java.util.regex.Matcher mm = java.util.regex.Pattern.compile("LI(\\d+)").matcher(s);
        StringBuffer sb = new StringBuffer();
        while (mm.find()) {
            mm.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(
                    argLabel(m, Integer.parseInt(mm.group(1)))));
        }
        mm.appendTail(sb);
        return sb.toString();
    }

    /** Second pass: turns the collected {@link ReportFact}s into rendered report entries,
     *  resolving the cause note for the NEVER and MIGHT_NOT buckets now that every method's
     *  verdict is known. A NEVER method that OWNS an on-cycle location {@code [introduces]}
     *  the divergence; otherwise it {@code [inherits from X]} the nearest non-terminating
     *  callee X (named by its display signature). MIGHT_NOT keeps the coarser "own loop" /
     *  "calls a method that might not terminate" cause. */
    static java.util.List<TerminationReport.Entry> buildReportEntries(
            java.util.List<ReportFact> facts, Set<String> cycleOwnerBases,
            ItsExporter.Result its, Program program) {
        Map<String, Set<String>> callees = directCallees(its, program);
        Set<String> neverMethods = new java.util.HashSet<String>();
        Set<String> mightNotMethods = new java.util.HashSet<String>();
        Set<String> closedWorldMethods = new java.util.HashSet<String>();
        Set<String> preconditionMethods = new java.util.HashSet<String>();
        for (ReportFact f : facts) {
            if (f.bucket == TerminationReport.Bucket.NEVER)
                neverMethods.add(f.method.presentationName());
            else if (f.bucket == TerminationReport.Bucket.MIGHT_NOT)
                mightNotMethods.add(f.method.presentationName());
            else if (f.bucket == TerminationReport.Bucket.CLOSED_WORLD)
                closedWorldMethods.add(f.method.presentationName());
            else if (f.bucket == TerminationReport.Bucket.PRECONDITION)
                preconditionMethods.add(f.method.presentationName());
        }
        Map<String, Method> byName = new java.util.HashMap<String, Method>();
        for (Method m : program.getMethods().values()) byName.put(m.presentationName(), m);

        // Stable presentation order WITHIN each bucket: declaring class, then method name,
        // then signature — so a reader scans by class, independent of the proof order.
        java.util.List<ReportFact> ordered = new java.util.ArrayList<ReportFact>(facts);
        ordered.sort(java.util.Comparator
                .comparing((ReportFact f) -> f.method.getDeclaringClass())
                .thenComparing(f -> f.method.getName())
                .thenComparing(f -> f.method.getSignature()));

        java.util.List<TerminationReport.Entry> out =
                new java.util.ArrayList<TerminationReport.Entry>(facts.size());
        for (ReportFact f : ordered) {
            String note = f.note;
            if (f.bucket == TerminationReport.Bucket.NEVER) {
                note = cycleOwnerBases.contains(f.method.functorBase())
                        ? "introduces"
                        : inheritedFrom(f.method, callees, neverMethods, byName);
            } else if (f.bucket == TerminationReport.Bucket.MIGHT_NOT && note == null) {
                note = cycleOwnerBases.contains(f.method.functorBase())
                        ? "own loop"
                        : mightNotCause(f.method, callees, neverMethods, mightNotMethods,
                                closedWorldMethods, preconditionMethods, byName);
            }
            out.add(new TerminationReport.Entry(reportSignature(f.method), f.bucket, note));
        }
        return out;
    }

    /** A method's report signature: {@code visibility [static] Class.name(params):ret}
     *  (e.g. {@code public static Init.main(String[]):void}), so a non-terminating line is
     *  attributable to a concrete declaration. */
    private static String reportSignature(Method m) {
        StringBuilder sb = new StringBuilder();
        String vis = m.visibility();
        if (!vis.isEmpty()) sb.append(vis).append(' ');
        if (m.isStatic()) sb.append("static ");
        return sb.append(displaySig(m)).toString();
    }

    /** A method's display signature, dropping the redundant {@code :void} return type on a
     *  constructor or static initialiser ({@code A.<init>()}, {@code A.<clinit>()}), which
     *  has no return type in Java source. Every other method keeps its return type. */
    private static String displaySig(Method m) {
        String d = m.displayName();
        String n = m.getName();
        if (("<init>".equals(n) || "<clinit>".equals(n)) && d.endsWith(":void"))
            d = d.substring(0, d.length() - ":void".length());
        return d;
    }

    /** Names the nearest non-terminating callee a NEVER method inherits its divergence from,
     *  as {@code "inherits from <displaySignature>"}. A breadth-first walk of the call graph
     *  returns the closest method in {@code neverMethods} (the direct callee when there is
     *  one), so {@code main} reports the loop-free callee it actually calls, not the deep
     *  loop owner. Among equally-near non-terminating callees an EXPLICIT call is preferred
     *  over a {@code <clinit>} class-initialiser (which the JVM triggers implicitly on first
     *  use rather than the method invoking it), so {@code m} that does {@code new A()} is
     *  reported as inheriting from {@code A.<init>}, not the static initialiser its
     *  construction happens to trigger. Falls back to a generic phrasing if no
     *  non-terminating callee is reachable. */
    private static String inheritedFrom(Method m, Map<String, Set<String>> callees,
            Set<String> neverMethods, Map<String, Method> byName) {
        String hit = nearestCallee(m, callees, neverMethods, byName);
        if (hit == null) return "inherits from a non-terminating callee";
        Method cm = byName.get(hit);
        return "inherits from " + (cm != null ? displaySig(cm) : hit);
    }

    /** Names the offending callee that makes an (own-loop-free) MIGHT_NOT method unproven:
     *  the nearest callee that is itself NEVER ({@code "calls non-terminating X"}, a proven
     *  divergence) or MIGHT_NOT ({@code "calls X, which might not terminate"}, merely
     *  unproven). Failing that, a method can be left unproven purely because it calls a
     *  conditionally-terminating callee, and the two conditional buckets name DIFFERENT
     *  situations at this call site:
     *  <ul>
     *    <li>a PRECONDITION callee's precondition comes from its proof and is NOT checked
     *        against the call sites — this call may well violate it, so the note is
     *        {@code "calls X, whose termination precondition is not established here"};</li>
     *    <li>a CLOSED_WORLD callee's precondition is derived from the call sites, so THIS
     *        call satisfies it by construction — the callee does terminate here, but that
     *        closed-world proof is not one the caller's own ranking can reuse (it sees the
     *        open-world summary), so the note is {@code "calls X, proven terminating only
     *        as this program calls it"} — a computed fact that never blames the call.</li>
     *  </ul>
     *  The suspect (may genuinely diverge) is the strongest cause, then the possibly-violated
     *  PRECONDITION, then CLOSED_WORLD; the generic phrasing remains only when nothing is
     *  attributable. */
    private static String mightNotCause(Method m, Map<String, Set<String>> callees,
            Set<String> neverMethods, Set<String> mightNotMethods,
            Set<String> closedWorldMethods, Set<String> preconditionMethods,
            Map<String, Method> byName) {
        Set<String> suspects = new java.util.HashSet<String>(neverMethods);
        suspects.addAll(mightNotMethods);
        suspects.remove(m.presentationName());
        String hit = nearestCallee(m, callees, suspects, byName);
        if (hit != null) {
            Method cm = byName.get(hit);
            String label = cm != null ? displaySig(cm) : hit;
            return neverMethods.contains(hit)
                    ? "calls non-terminating " + label
                    : "calls " + label + ", which might not terminate";
        }
        String pc = nearestCallee(m, callees, preconditionMethods, byName);
        if (pc != null) {
            Method cm = byName.get(pc);
            return "calls " + (cm != null ? displaySig(cm) : pc)
                    + ", whose termination precondition is not established here";
        }
        String cw = nearestCallee(m, callees, closedWorldMethods, byName);
        if (cw != null) {
            Method cm = byName.get(cw);
            return "calls " + (cm != null ? displaySig(cm) : cw)
                    + ", proven terminating only as this program calls it";
        }
        return "calls a method that might not terminate";
    }

    /** Breadth-first walk of the call graph from {@code m}'s callees, returning the nearest
     *  callee (by {@code presentationName}) contained in {@code target}, or null if none is
     *  reachable. Among equally-near hits an EXPLICIT call is preferred over an implicitly
     *  triggered {@code <clinit>} class-initialiser — so a method that does {@code new A()}
     *  is attributed to {@code A.<init>}, not the static initialiser its construction triggers. */
    private static String nearestCallee(Method m, Map<String, Set<String>> callees,
            Set<String> target, Map<String, Method> byName) {
        java.util.Deque<String> queue = new java.util.ArrayDeque<String>();
        Set<String> seen = new java.util.HashSet<String>();
        String self = m.presentationName();
        queue.add(self); seen.add(self);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            String clinitFallback = null;
            for (String callee : callees.getOrDefault(cur, java.util.Collections.<String>emptySet())) {
                if (target.contains(callee)) {
                    Method cm = byName.get(callee);
                    if (cm != null && "<clinit>".equals(cm.getName())) {
                        if (clinitFallback == null) clinitFallback = callee;  // implicit trigger: defer
                    } else {
                        return callee;                                        // explicit call: prefer
                    }
                }
            }
            if (clinitFallback != null) return clinitFallback;
            for (String callee : callees.getOrDefault(cur, java.util.Collections.<String>emptySet()))
                if (seen.add(callee)) queue.add(callee);
        }
        return null;
    }

    /** Direct caller→callee map (by {@code presentationName}) read off the whole-program
     *  ITS: a transition whose endpoints belong to different methods is a call edge. Unlike
     *  {@code BottomUpCallOrder}, ownership is the location's own block-functor base
     *  (longest-match, via {@link #ownerByLocation}), NOT {@code ItsExporter.methodByLocation}
     *  — the latter attributes a call-site-specialised callee block (e.g. {@code b_A_init_…__nc})
     *  to the CALLER it was inlined into, which would collapse every call edge onto whichever
     *  callee block carries no specialisation tag (the same hazard the cycle-owner set avoids).
     *  The functor base names the real owner regardless of the inlining site. */
    private static Map<String, Set<String>> directCallees(ItsExporter.Result its, Program program) {
        Map<String, String> owner = ownerByLocation(its, program);
        Map<String, Set<String>> succ = new java.util.HashMap<String, Set<String>>();
        for (fr.univreunion.bcterm.its.ItsTransition t : its.its.transitions()) {
            String caller = owner.get(t.source().name());
            String callee = owner.get(t.target().name());
            if (caller == null || callee == null || caller.equals(callee)) continue;
            succ.computeIfAbsent(caller, k -> new java.util.LinkedHashSet<String>()).add(callee);
        }
        return succ;
    }

    /** Maps each ITS location to the {@code presentationName} of the method whose block
     *  functor base owns it (longest match, like {@link #cycleOwnerBases}) — the call-site
     *  specialisation tag is ignored, so an inlined callee block resolves to the callee, not
     *  the caller it was inlined into. */
    private static Map<String, String> ownerByLocation(ItsExporter.Result its, Program program) {
        java.util.List<Method> methods = new java.util.ArrayList<Method>(program.getMethods().values());
        Map<String, String> owner = new java.util.HashMap<String, String>();
        for (ItsLocation l : its.its.locations()) {
            String loc = l.name();
            Method best = null;
            for (Method m : methods) {
                String base = m.functorBase();
                if ((best == null || base.length() > best.functorBase().length())
                        && locationBelongsTo(loc, base))
                    best = m;
            }
            if (best != null) owner.put(loc, best.presentationName());
        }
        return owner;
    }

    /** Method functor bases that OWN an on-cycle location. For each such location, the owning
     *  base is the longest method functor base it {@code b_<base>_…}/{@code m_<base>}-matches
     *  (longest wins, disambiguating e.g. {@code main} vs {@code main_term}) — the location's
     *  intrinsic owner, independent of any call-site specialisation tag. */
    static Set<String> cycleOwnerBases(Set<String> onCycle, Program program) {
        java.util.List<String> bases = new java.util.ArrayList<String>();
        for (Method m : program.getMethods().values()) bases.add(m.functorBase());
        Set<String> owners = new java.util.HashSet<String>();
        for (String loc : onCycle) {
            String best = null;
            for (String base : bases) {
                if ((best == null || base.length() > best.length()) && locationBelongsTo(loc, base))
                    best = base;
            }
            if (best != null) owners.add(best);
        }
        return owners;
    }

    /** Whether ITS location {@code loc} is a block/entry of the method whose functor base is
     *  {@code base} (mirrors {@code TerminationReporter.belongsTo}). */
    private static boolean locationBelongsTo(String loc, String base) {
        return loc.equals("m_" + base)
                || loc.startsWith("m_" + base + "__")
                || loc.startsWith("b_" + base + "_");
    }
}
