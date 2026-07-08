package fr.univreunion.bcterm.clp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis;
import fr.univreunion.bcterm.analysis.cyclicity.CyclicityEffects;
import fr.univreunion.bcterm.analysis.pathlength.ExtendPL;
import fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron;
import fr.univreunion.bcterm.analysis.sharing.BytecodeSharingAnalysis;
import fr.univreunion.bcterm.analysis.typing.BytecodeTypeAnalysis;
import fr.univreunion.bcterm.bytecode.AddInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLengthInstruction;
import fr.univreunion.bcterm.bytecode.ArrayLoadInstruction;
import fr.univreunion.bcterm.bytecode.ArrayStoreInstruction;
import fr.univreunion.bcterm.bytecode.GetStaticInstruction;
import fr.univreunion.bcterm.bytecode.NewArrayInstruction;
import fr.univreunion.bcterm.bytecode.PutStaticInstruction;
import fr.univreunion.bcterm.bytecode.SubInstruction;
import fr.univreunion.bcterm.bytecode.MulInstruction;
import fr.univreunion.bcterm.bytecode.DivInstruction;
import fr.univreunion.bcterm.bytecode.ShlInstruction;
import fr.univreunion.bcterm.bytecode.ShrInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueIntOpInstruction;
import fr.univreunion.bcterm.bytecode.CatchInstruction;
import fr.univreunion.bcterm.bytecode.BytecodeInstruction;
import fr.univreunion.bcterm.bytecode.CallInstruction;
import fr.univreunion.bcterm.bytecode.ConstInstruction;
import fr.univreunion.bcterm.bytecode.DupInstruction;
import fr.univreunion.bcterm.bytecode.PopInstruction;
import fr.univreunion.bcterm.bytecode.GetFieldInstruction;
import fr.univreunion.bcterm.bytecode.IfCmpInstruction;
import fr.univreunion.bcterm.bytecode.IfEqOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IfNeOfTypeInstruction;
import fr.univreunion.bcterm.bytecode.IncInstruction;
import fr.univreunion.bcterm.bytecode.LoadInstruction;
import fr.univreunion.bcterm.bytecode.NegInstruction;
import fr.univreunion.bcterm.bytecode.OpaqueUnaryInstruction;
import fr.univreunion.bcterm.bytecode.NewInstruction;
import fr.univreunion.bcterm.bytecode.StackShuffleInstruction;
import fr.univreunion.bcterm.bytecode.PutFieldInstruction;
import fr.univreunion.bcterm.bytecode.StoreInstruction;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTarget;
import fr.univreunion.bcterm.clp.ClpPlRelationBuilder.CallTargetResolver;
import fr.univreunion.bcterm.program.BasicBlock;
import fr.univreunion.bcterm.program.CFG;
import fr.univreunion.bcterm.program.Method;
import fr.univreunion.bcterm.program.Program;

/**
 * Def 50/51 polyhedral callee summaries (Spoto-Mesnard-Payet TOPLAS 2010,
 * pp.41-42). Computes, per {@code (method, call context)}, the relation between
 * the method's input path lengths and its <em>output frame</em> — the final
 * length of every local (so a modified parameter's growth is visible) plus, for
 * a value-returning method, the returned value's length ({@code so0}). The
 * summary is a single {@link PLPolyhedron} {@code PL_{argc, 0 → n, so_c}}.
 *
 * <p>The summary of a method is the least fixpoint of a forward path-length
 * analysis of its body: each block's transfer composes the per-instruction
 * denotations (Def 37, via {@link PolyClpRelationBuilder#denot}) for non-call
 * instructions and {@code extend^PL} ({@link ExtendPL}, Def 44) with the current
 * callee summary for calls; control-flow joins use convex hull and loop heads use
 * widening (Bagnara 2005). An outer fixpoint over the {@code (method, context)}
 * call graph, again with widening, resolves (mutual) recursion.
 *
 * <p><b>Constructor / mutation effects.</b> Keeping the output locals lets a
 * callee's effect on a <em>modified</em> parameter flow back to the caller: at a
 * call, a caller variable that is a definite alias of a modified callee parameter
 * inherits that parameter's output length (the MSA-out/MLA-out groups of
 * {@link ExtendPL}). Definite aliases are found by value numbering that threads
 * names across <em>single-predecessor</em> edges (sound: no control-flow join is
 * crossed), which captures the {@code new X(…); <init>} idiom even though javac
 * splits the {@code new}/{@code dup} and the {@code invokespecial} into separate
 * basic blocks — the surviving {@code new} reference still aliases the constructor
 * receiver. This is what gives {@code new ListEx(head, tail)} the length
 * {@code 1 + len(tail)} and so closes the recursive list builders.
 *
 * <p>Keyed by the callee predicate functor ({@code m_<name><suffix>}) so
 * {@link PolyClpRelationBuilder} can look the summary up at a call site, project
 * it to the input→return relation, and inject {@code RET ≤ summary(actual inputs)}
 * on the complete-call clause.
 *
 * <p>Soundness: every transfer over-approximates the concrete path-length
 * semantics and the fixpoint uses widening, so each summary over-approximates the
 * true input→output relation; the builder injects only a genuinely bounded
 * relation (never {@code ⊤}/{@code ⊥}). The computation is defensive — any failure
 * leaves the summary at its current (uninjected) value.
 */
public final class ReturnSummaries {

    private ReturnSummaries() {}

    private static final int MAX_OUTER = 40;
    private static final int MAX_INNER = 400;

    /**
     * Method presentation names in the callees-first (bottom-up) order of the last
     * {@link #compute} — the unit-level reverse-topological seed order projected onto
     * methods, first occurrence winning. A streamed export builds fragments in this
     * order so a method's ITS-reachable closure is complete when its own fragment
     * lands (see ItsExporter.buildFrom). Same single-shot publication style as the
     * exporter's phase-time statics; empty before the first compute.
     */
    private static volatile List<String> lastSeedMethodOrder = java.util.Collections.emptyList();

    public static List<String> lastSeedMethodOrder() { return lastSeedMethodOrder; }

    /**
     * Hook invoked at every in-body call site with the caller's forward path-length state
     * <em>before</em> the call is composed (the actuals sit at output-stack slots
     * {@code so_x … so_{x+argc-1}}). Used by {@link NumericCallContexts} to capture the
     * numeric precondition each call site imposes on its callee; {@code null} on the hot
     * summary path, where {@link #applyBlock} skips it entirely (byte-identical).
     */
    interface CallObserver {
        void observe(BasicBlock block, int instrIndex, CallInstruction call,
                PLPolyhedron stateBeforeCall, int x, int argc);
    }

    /**
     * Hard frame-size limit (adversarial protection). The fine-grained TOPLAS §8 worst-case
     * cap is the per-variable one in {@link fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron#LOCALS_TRACKED}
     * (it forgets the highest local slots so every polyhedron stays sparse). That keeps the
     * <em>constraint</em> complexity bounded but the polyhedral environment still carries one
     * (sparse) dimension per local, so a degenerate method with hundreds of locals — generated
     * code, giant switches — would still allocate huge environments by the million.
     *
     * <p>This limit catches only those pathological frames: a method whose local count exceeds
     * it gets the whole-method worst-case assumption — its body summary is left at ⊤ and its
     * per-unit fixpoint is skipped, so the huge polyhedra are never built. Sound (⊤
     * over-approximates; callers learn nothing, as from an external call) at the cost of
     * reporting such a method UNKNOWN. The default is far above any hand-written method (and
     * above every frame seen in real corpora), so it never fires on ordinary code — the
     * per-variable cap does the real work. Tunable via {@code -Dbcterm.localsHardCap}
     * (0 or negative disables it).
     */
    private static final int LOCALS_HARD_CAP =
            Integer.getInteger("bcterm.localsHardCap", 64).intValue();

    /** One {@code (method, context)} analysis unit with its precomputed data. */
    private static final class Unit {
        final Method method;
        final String functor;
        final int argc;
        final int n;
        final boolean nonVoid;
        final BytecodeCyclicityAnalysis.Result cyclicity;
        final BytecodeSharingAnalysis.Result sharing;
        final BytecodeTypeAnalysis.Result typing;
        final BasicBlock entry;
        final Map<BasicBlock, Integer> stackAt;
        final Set<BasicBlock> loopHeads;
        final Map<BasicBlock, Vn> entryVn;   // value names at each block's entry

        Unit(Method method, String functor, int argc, int n, boolean nonVoid,
                BytecodeCyclicityAnalysis.Result cyclicity,
                BytecodeSharingAnalysis.Result sharing,
                BytecodeTypeAnalysis.Result typing,
                BasicBlock entry, Map<BasicBlock, Integer> stackAt,
                Set<BasicBlock> loopHeads, Map<BasicBlock, Vn> entryVn) {
            this.method = method; this.functor = functor; this.argc = argc; this.n = n;
            this.nonVoid = nonVoid; this.cyclicity = cyclicity; this.sharing = sharing;
            this.typing = typing; this.entry = entry; this.stackAt = stackAt;
            this.loopHeads = loopHeads; this.entryVn = entryVn;
        }
    }

    /**
     * Notified once every {@code (method, context)} unit of a strongly connected
     * component of the call-summary graph has reached its final summary, in the
     * bottom-up order the SCC-condensed outer fixpoint finalises them
     * ({@code -Dbcterm.summaryScc}). A streamed export uses this to build and ship a
     * finalised SCC's fragments while the fixpoint is still climbing the higher SCCs.
     * The argument is the SCC's callee predicate functors ({@code m_…}); map back to
     * methods via the functor naming ({@code Method.functorBase}/context suffix).
     */
    public interface SccListener {
        void finalized(List<String> sccFunctors);
    }

    /**
     * Computes the body summaries for every {@code (method, context)} pair.
     *
     * @return functor → summary {@code PL_{argc,0→n,so_c}} (so_c = 1 non-void, 0 void)
     */
    public static Map<String, PLPolyhedron> compute(Program program,
            Map<Method, Integer> initLocals, CyclicityEffects.Summary cycEffects,
            Map<Method, Set<ClpPlContext>> contexts, CallTargetResolver resolver) {
        return compute(program, initLocals, cycEffects, contexts, resolver, null);
    }

    /**
     * As {@link #compute(Program, Map, CyclicityEffects.Summary, Map, CallTargetResolver)},
     * but reports each SCC to {@code sccListener} as it is finalised (only under
     * {@code -Dbcterm.summaryScc}; {@code null} = no notification).
     */
    public static Map<String, PLPolyhedron> compute(Program program,
            Map<Method, Integer> initLocals, CyclicityEffects.Summary cycEffects,
            Map<Method, Set<ClpPlContext>> contexts, CallTargetResolver resolver,
            SccListener sccListener) {

        // Diagnostic hook: -Dbcterm.timeSummaries reports the unit count, the number of
        // per-unit fixpoint re-evaluations the chaotic iteration performed, and the wall
        // time — to tell a "many cheap units" cost from a "few expensive units" one.
        // Inert when unset; mirrors the bcterm.forkJfr / timeCyclicity hooks.
        boolean timeIt = Boolean.getBoolean("bcterm.timeSummaries");
        // Prototype probe (chantier pré-passe overlap): record when each unit is LAST
        // evaluated (= its summary is final, since the fixpoint is ~1.1 reEvals/unit) to
        // measure whether summary finalisation is spread over the fixpoint (leaves early,
        // enabling a build-pipeline overlap) or clustered at the end. Inert unless set.
        boolean profileFinal = Boolean.getBoolean("bcterm.summaryFinalizeProfile");
        long t0 = (timeIt || profileFinal) ? System.nanoTime() : 0L;
        java.util.Map<String, Long> lastEvalNs =
                profileFinal ? new java.util.HashMap<String, Long>() : null;
        long reEvals = 0;

        List<Unit> units = new ArrayList<Unit>();
        Map<String, PLPolyhedron> table = new LinkedHashMap<String, PLPolyhedron>();
        Map<String, String> methodByFunctor = new LinkedHashMap<String, String>();

        for (Map.Entry<Method, Set<ClpPlContext>> e : contexts.entrySet()) {
            Method method = e.getKey();
            if (method.isUnsupported()) continue;   // not modelled — no return summary
            Integer argcI = initLocals.get(method);
            if (argcI == null) continue;
            int argc = argcI.intValue();
            int n = PolyClpRelationBuilder.maxLocals(method, argc);
            boolean nonVoid = !"void".equals(method.getOutputType());
            int soc = nonVoid ? 1 : 0;
            // Pathological wide-frame protection: a method with hundreds of locals would build
            // huge (if sparse) polyhedral environments by the million. Make the whole-method
            // worst-case assumption — leave the body summary at ⊤ and skip its fixpoint unit so
            // the giant polyhedra are never allocated. Sound (⊤ over-approximates), at the cost
            // of reporting this method UNKNOWN. Ordinary code stays well under the limit and is
            // handled precisely by the per-variable cap (PLPolyhedron.LOCALS_TRACKED).
            boolean overCap = LOCALS_HARD_CAP > 0 && n > LOCALS_HARD_CAP;
            for (ClpPlContext context : e.getValue()) {
                String functor = "m_" + method.functorBase() + context.suffix();
                methodByFunctor.put(functor, method.presentationName());
                if (overCap) {
                    table.put(functor, PLPolyhedron.top(argc, 0, n, soc));
                    continue;   // no unit → fixpoint never touches it; summary stays sound ⊤
                }
                Unit unit = buildUnit(program, method, argc, n, nonVoid, context,
                        cycEffects, functor, resolver);
                if (unit != null) {
                    table.put(functor, PLPolyhedron.bottom(argc, 0, n, soc));   // ascending seed
                    units.add(unit);
                } else {
                    // buildUnit absorbed a failure: no unit will ever raise this entry, so a
                    // ⊥ seed would stand as the final summary — "this callee never returns" —
                    // and erase every caller behaviour after the call site. ⊤ is the sound
                    // worst case: callers learn nothing (as from an external call).
                    table.put(functor, PLPolyhedron.top(argc, 0, n, soc));
                }
            }
        }

        // Outer fixpoint over the call graph with widening, by dependency-driven
        // chaotic iteration. A round-robin pass recomputes every unit every round;
        // but a unit's summary is a monotone function of (its fixed body) and (the
        // summaries of the methods it calls), so recomputing a unit whose callees
        // did not change is a no-op — old.widen(old.join(computed)) with computed ≤
        // old yields old. Skipping it is therefore exact, not an approximation.
        //
        // This matters for memory, not just speed: each unitSummary allocates many
        // transient Apron polyhedra whose native memory is reclaimed only when the
        // JVM GC eventually lets Apron's Cleaner run; recomputing all 2663 units
        // every round floods native RSS faster than it is reclaimed. Touching a unit
        // only when a callee changed cuts that churn by the call-graph depth.
        //
        // dependents.get(f) = the units that read functor f's summary; computed once
        // from a static (reachability-superset) scan so no real dependency is missed.
        Map<String, Unit> unitByFunctor = new LinkedHashMap<String, Unit>();
        for (Unit unit : units) unitByFunctor.put(unit.functor, unit);
        Map<String, Set<String>> dependents = new HashMap<String, Set<String>>();
        // forward.get(f) = the intra-table callee units f reads — the reverse of dependents.
        // Kept to seed the worklist in reverse-topological (callees-first) order below.
        Map<String, Set<String>> forward = new LinkedHashMap<String, Set<String>>();
        Set<String> universalDependents = new LinkedHashSet<String>();   // re-run on ANY change (dep scan failed)
        for (Unit unit : units) {
            Set<String> deps = collectDeps(unit, resolver, false);
            if (deps == null) { universalDependents.add(unit.functor); continue; }
            Set<String> fwd = new LinkedHashSet<String>();
            for (String dep : deps) {
                if (unitByFunctor.containsKey(dep)) {  // only intra-table edges propagate change
                    dependents.computeIfAbsent(dep, k -> new LinkedHashSet<String>()).add(unit.functor);
                    fwd.add(dep);
                }
            }
            forward.put(unit.functor, fwd);
        }

        // Reverse-topological seed order: process a unit's callees before the unit, so each
        // acyclic unit settles in one pass instead of being re-woken each time a callee rises
        // from bottom. Computed as an iterative DFS post-order over the forward graph (a node
        // is appended after all its callees), which lists callees first; iterative to stay safe
        // on deep call chains. Cycles are entered once and the worklist resolves the remaining
        // intra-SCC ascent. Units whose dep scan failed read every summary, so they are seeded
        // last. This reorders ONLY the initial seed — chaotic iteration with widening converges
        // to the SAME least fixpoint regardless of visit order, so every summary, the exported
        // ITS, and every verdict are byte-identical; this trades re-evaluations for nothing else.
        List<String> seedOrder = new ArrayList<String>(units.size());
        Set<String> visited = new HashSet<String>();
        for (Unit unit : units) {
            String root = unit.functor;
            if (!forward.containsKey(root) || !visited.add(root)) continue;
            Deque<String> stack = new ArrayDeque<String>();
            Deque<Iterator<String>> iters = new ArrayDeque<Iterator<String>>();
            stack.push(root); iters.push(forward.get(root).iterator());
            while (!stack.isEmpty()) {
                Iterator<String> it = iters.peek();
                boolean descended = false;
                while (it.hasNext()) {
                    String w = it.next();
                    if (forward.containsKey(w) && visited.add(w)) {
                        stack.push(w); iters.push(forward.get(w).iterator());
                        descended = true; break;
                    }
                }
                if (!descended) { seedOrder.add(stack.pop()); iters.pop(); }
            }
        }
        seedOrder.addAll(universalDependents);   // depend on everything → seed after the rest

        // METHOD-level callees-first order for a streamed export (published for
        // ItsExporter.buildFrom; derived data only — the fixpoint below is unaffected,
        // and the whole computation is skipped unless -Dbcterm.streamExport is on).
        // NOT a projection of seedOrder, for two reasons measured on Kitten: (1) there
        // a unit whose dep scan failed is seeded last, stranding heavily-called leaf
        // callees (Indy string concat …) at the end, which reopens every caller's
        // closure; (2) the wake-up graph follows the single resolve() target — what
        // unitSummary READS — while the emitted ITS fans out over every CHA dispatch
        // target (PolyItsEmitter/resolveAll), so the ORDER graph must fan out too or
        // dispatch-only callees (types/VoidType.canBeAssignedToSpecial …) get no
        // in-edges and land arbitrarily late. A method whose own scan failed merely
        // contributes no OUT-edges (order heuristic only — the streaming consumer must
        // verify closure completeness regardless).
        if (Boolean.getBoolean("bcterm.streamExport")) {
            Map<String, Set<String>> mForward = new LinkedHashMap<String, Set<String>>();
            for (Unit u : units) {
                Set<String> deps = collectDeps(u, resolver, true);
                if (deps == null) continue;
                String mf = u.method.presentationName();
                Set<String> out = mForward.get(mf);
                if (out == null) mForward.put(mf, out = new LinkedHashSet<String>());
                for (String d : deps) {
                    String md = methodByFunctor.get(d);
                    if (md != null && !md.equals(mf)) out.add(md);
                }
            }
            List<String> methodOrder = new ArrayList<String>();
            Set<String> mVisited = new HashSet<String>();
            for (String f : methodByFunctor.values()) {
                if (!mVisited.add(f)) continue;
                Deque<String> mStack = new ArrayDeque<String>();
                Deque<Iterator<String>> mIters = new ArrayDeque<Iterator<String>>();
                mStack.push(f);
                mIters.push(mForward.getOrDefault(f, java.util.Collections.<String>emptySet()).iterator());
                while (!mStack.isEmpty()) {
                    Iterator<String> it = mIters.peek();
                    boolean descended = false;
                    while (it.hasNext()) {
                        String w = it.next();
                        if (mVisited.add(w)) {
                            mStack.push(w);
                            mIters.push(mForward.getOrDefault(w, java.util.Collections.<String>emptySet()).iterator());
                            descended = true; break;
                        }
                    }
                    if (!descended) { methodOrder.add(mStack.pop()); mIters.pop(); }
                }
            }
            lastSeedMethodOrder = methodOrder;
        } else {
            lastSeedMethodOrder = java.util.Collections.emptyList();
        }

        // Optional native-memory pacing. Each unitSummary allocates many transient Apron
        // polyhedra that become unreachable when it returns, but their (off-heap) native
        // backing is freed only once the GC enqueues the wrappers for Apron's Cleaner. At
        // whole-jar scale the tiny on-heap wrappers rarely trigger a GC, so transient
        // native RSS outruns reclamation. A periodic System.gc() forces that enqueue so
        // the Cleaner keeps pace, bounding peak RSS. Off by default (0) — no effect on the
        // small-input / test-suite path; enabled for the whole-jar export subprocess.
        int gcEvery = Integer.getInteger("bcterm.gcEveryUnits", 0).intValue();
        long[] processedBox = {0};
        long[] reEvalsBox = {reEvals};

        // SCC-condensed outer fixpoint (-Dbcterm.summaryScc): instead of one global
        // worklist, decompose the call-summary graph into strongly connected components
        // and relax them bottom-up (callees before callers). The moment an SCC stabilises
        // its summaries are FINAL — every callee it reads sits in an already-finished lower
        // SCC and no later relaxation can raise it — so a streamed export can build and ship
        // that SCC's fragments while the fixpoint climbs the higher SCCs (the parent then
        // proves during the pre-pass instead of idling). Chaotic iteration with widening
        // reaches the same least fixpoint regardless of the relaxation schedule, so this is
        // byte-identical to the global worklist; the listener (when supplied) is the only
        // added effect. Gated on no universal-dependent units: a unit whose dependency scan
        // failed reads every summary, so it cannot be placed in the condensation without
        // pulling its whole reachable cone into one SCC — those runs keep the global path.
        if (Boolean.getBoolean("bcterm.summaryScc") && universalDependents.isEmpty()) {
            for (List<String> scc : tarjanSccs(forward, unitByFunctor.keySet())) {
                boolean singleton = scc.size() == 1;
                Set<String> sccSet = singleton
                        ? java.util.Collections.singleton(scc.get(0))
                        : new HashSet<String>(scc);
                Deque<String> w = new ArrayDeque<String>(scc);
                Set<String> inW = new LinkedHashSet<String>(scc);
                long budget = (long) MAX_OUTER * Math.max(1, scc.size());
                boolean sccConverged = true;
                while (!w.isEmpty()) {
                    if (budget-- <= 0) { sccConverged = false; break; }
                    if (gcEvery > 0 && (++processedBox[0] % gcEvery) == 0) System.gc();
                    reEvalsBox[0]++;
                    String f = w.poll();
                    inW.remove(f);
                    if (relaxUnit(f, unitByFunctor, table, resolver, cycEffects, lastEvalNs, t0)) {
                        // wake only intra-SCC readers: cross-SCC callers live in later SCCs
                        // and read this now-final value once, when their own SCC runs.
                        for (String dep : dependents.getOrDefault(f, java.util.Collections.<String>emptySet()))
                            if (sccSet.contains(dep) && inW.add(dep)) w.add(dep);
                    }
                }
                if (!sccConverged) {
                    // This SCC did not stabilise within its widening budget: top it out so
                    // every summary it exposes is the sound unconstrained relation.
                    for (String f : scc) {
                        Unit unit = unitByFunctor.get(f);
                        PLPolyhedron prev = table.put(f,
                                PLPolyhedron.top(unit.argc, 0, unit.n, unit.nonVoid ? 1 : 0));
                        if (prev != null) prev.dispose();
                    }
                }
                if (sccListener != null) sccListener.finalized(scc);
            }
            reEvals = reEvalsBox[0];
        } else {
            Deque<String> work = new ArrayDeque<String>();
            Set<String> inWork = new LinkedHashSet<String>();
            for (String f : seedOrder) { work.add(f); inWork.add(f); }
            boolean converged = true;
            long budget = (long) MAX_OUTER * Math.max(1, units.size());   // same worst-case bound as round-robin
            while (!work.isEmpty()) {
                if (budget-- <= 0) { converged = false; break; }
                if (gcEvery > 0 && (++processedBox[0] % gcEvery) == 0) System.gc();
                reEvalsBox[0]++;
                String f = work.poll();
                inWork.remove(f);
                if (relaxUnit(f, unitByFunctor, table, resolver, cycEffects, lastEvalNs, t0)) {
                    for (String dep : dependents.getOrDefault(f, java.util.Collections.<String>emptySet()))
                        if (inWork.add(dep)) work.add(dep);
                    for (String dep : universalDependents)
                        if (inWork.add(dep)) work.add(dep);
                }
            }
            reEvals = reEvalsBox[0];
            if (!converged) {
                // Call-graph fixpoint did not stabilise within MAX_OUTER rounds (with widening this
                // should not happen): the summaries are still ascending — i.e. too tight relative to
                // the post-fixpoint — which would be unsound. Top-out every unit so each callee
                // summary is the sound unconstrained relation (callers prove nothing from them).
                for (Unit unit : units) {
                    PLPolyhedron prev = table.put(unit.functor,
                            PLPolyhedron.top(unit.argc, 0, unit.n, unit.nonVoid ? 1 : 0));
                    if (prev != null) prev.dispose();   // superseded distinct entry, unreferenced
                }
            }
        }
        if (timeIt) {
            System.err.printf("[timeSummaries] units=%d reEvals=%d (%.1f/unit) univDep=%d total=%.0fms%n",
                    units.size(), reEvals,
                    units.isEmpty() ? 0.0 : (double) reEvals / units.size(),
                    universalDependents.size(),
                    (System.nanoTime() - t0) / 1e6);
        }
        if (lastEvalNs != null) {
            double total = (System.nanoTime() - t0) / 1e6;
            // Per-method fragment-ready time = max last-eval over the method's contexts
            // (a fragment builds every context, so it can stream only once all are final).
            java.util.Map<String, Double> methReady = new java.util.HashMap<String, Double>();
            for (Unit u : units) {
                Long ns = lastEvalNs.get(u.functor);
                if (ns == null) continue;
                double ms = ns.longValue() / 1e6;
                String pn = u.method.presentationName();
                Double cur = methReady.get(pn);
                if (cur == null || ms > cur.doubleValue()) methReady.put(pn, Double.valueOf(ms));
            }
            java.util.List<Double> uT = new java.util.ArrayList<Double>();
            for (Long ns : lastEvalNs.values()) uT.add(Double.valueOf(ns.longValue() / 1e6));
            java.util.List<Double> mT = new java.util.ArrayList<Double>(methReady.values());
            java.util.Collections.sort(uT);
            java.util.Collections.sort(mT);
            System.err.printf("[summaryProfile] total=%.0fms units=%d methods=%d%n",
                    total, uT.size(), mT.size());
            // CDF: fraction final by each decile of total time, and the overlap-able mass
            // = area under the CDF (mean earliness) — how much proof could start before the
            // fixpoint ends if a fragment streamed the instant its summary set finalised.
            for (int d = 1; d <= 10; d++) {
                double cut = total * d / 10.0;
                System.err.printf("[summaryProfile]  t<=%5.0fms (%3d%%): units %4d/%4d (%2.0f%%)  methods %4d/%4d (%2.0f%%)%n",
                        cut, d * 10,
                        countLe(uT, cut), uT.size(), 100.0 * countLe(uT, cut) / Math.max(1, uT.size()),
                        countLe(mT, cut), mT.size(), 100.0 * countLe(mT, cut) / Math.max(1, mT.size()));
            }
            double sumU = 0; for (Double v : uT) sumU += v;
            double sumM = 0; for (Double v : mT) sumM += v;
            // Mean finalisation time: if a fragment streamed at its ready time, the parent's
            // proof of that method could start ~ (total - ready) earlier vs today (proof only
            // begins after the whole fixpoint). Mean earliness = total - mean(ready).
            System.err.printf("[summaryProfile] mean unit-final=%.0fms (earliness %.0fms)  mean method-ready=%.0fms (earliness %.0fms)%n",
                    sumU / Math.max(1, uT.size()), total - sumU / Math.max(1, uT.size()),
                    sumM / Math.max(1, mT.size()), total - sumM / Math.max(1, mT.size()));
            if (Boolean.getBoolean("bcterm.summaryFinalizeDump"))
                for (Map.Entry<String, Double> e : methReady.entrySet())
                    System.err.printf("[summaryReady] %.0f\t%s%n", e.getValue(), e.getKey());
        }
        return table;
    }

    /** Count of sorted values ≤ cut (linear; only used by the finalize-profile probe). */
    private static int countLe(java.util.List<Double> sorted, double cut) {
        int c = 0;
        for (Double v : sorted) { if (v.doubleValue() <= cut) c++; else break; }
        return c;
    }

    /**
     * One chaotic-iteration relaxation of unit {@code f}: recompute its summary against
     * the current {@code table}, join+widen it into the ascending value, and — on strict
     * growth — store the new value, dispose the old, and return {@code true} (the caller
     * then wakes {@code f}'s dependents in whatever scope it iterates). No growth: the
     * recomputed value is discarded and {@code false} returned. A failed recompute tops the
     * unit out (⊤ is final and keeps the ascent monotone). Records the finalize-profile
     * timestamp when {@code lastEvalNs != null}. Shared verbatim by the global and the
     * SCC-condensed outer fixpoints so both relax a unit identically.
     */
    private static boolean relaxUnit(String f, Map<String, Unit> unitByFunctor,
            Map<String, PLPolyhedron> table, CallTargetResolver resolver,
            CyclicityEffects.Summary cycEffects, Map<String, Long> lastEvalNs, long t0) {
        if (lastEvalNs != null) lastEvalNs.put(f, Long.valueOf(System.nanoTime() - t0));
        Unit unit = unitByFunctor.get(f);
        PLPolyhedron old = table.get(f);
        PLPolyhedron next;
        try {
            PLPolyhedron computed = unitSummary(unit, table, resolver, cycEffects);
            PLPolyhedron joined = old.join(computed);   // fresh
            next = old.widen(joined);                   // fresh
            joined.dispose();     // intermediate, owned, dead
            computed.dispose();   // unitSummary's escaping result, ours, dead after the join
        } catch (RuntimeException ex) {
            // The summary computation failed mid-ascent. Keeping the current value would
            // freeze an under-approximation of the fixpoint (the ⊥-seed trap in a milder
            // form: behaviours the remaining rounds would have added are erased). ⊤ is
            // the greatest element, so the ascent stays monotone and this entry is final.
            next = PLPolyhedron.top(unit.argc, 0, unit.n, unit.nonVoid ? 1 : 0);
        }
        if (next != old && !next.leq(old)) {     // strictly grew
            table.put(f, next);
            old.dispose();        // superseded table entry: unreferenced now (deps re-read fresh)
            return true;
        } else if (next != old) {
            next.dispose();       // no growth: the freshly computed value is discarded, old kept
        }
        return false;
    }

    /**
     * Strongly connected components of the call-summary graph {@code forward} (functor →
     * its intra-table callee functors), by an iterative Tarjan over {@code nodes}. Tarjan
     * emits each component once all components reachable from it are done, i.e. in reverse
     * topological order of the condensation — callees before callers — which is exactly the
     * bottom-up order the SCC-condensed fixpoint relaxes them. Iterative (explicit stacks)
     * to stay safe on the deep call chains a whole jar produces.
     */
    private static List<List<String>> tarjanSccs(Map<String, Set<String>> forward,
            Set<String> nodes) {
        Map<String, Integer> index = new HashMap<String, Integer>();
        Map<String, Integer> low = new HashMap<String, Integer>();
        Set<String> onStack = new HashSet<String>();
        Deque<String> comp = new ArrayDeque<String>();      // the running component stack
        List<List<String>> out = new ArrayList<List<String>>();
        int[] idx = {0};
        Deque<String> dfs = new ArrayDeque<String>();
        Deque<Iterator<String>> iters = new ArrayDeque<Iterator<String>>();
        for (String start : nodes) {
            if (index.containsKey(start)) continue;
            index.put(start, idx[0]); low.put(start, idx[0]); idx[0]++;
            comp.push(start); onStack.add(start);
            dfs.push(start);
            iters.push(forward.getOrDefault(start, java.util.Collections.<String>emptySet()).iterator());
            while (!dfs.isEmpty()) {
                String v = dfs.peek();
                Iterator<String> it = iters.peek();
                boolean descended = false;
                while (it.hasNext()) {
                    String w = it.next();
                    if (!index.containsKey(w)) {
                        index.put(w, idx[0]); low.put(w, idx[0]); idx[0]++;
                        comp.push(w); onStack.add(w);
                        dfs.push(w);
                        iters.push(forward.getOrDefault(w, java.util.Collections.<String>emptySet()).iterator());
                        descended = true; break;
                    } else if (onStack.contains(w)) {
                        low.put(v, Integer.valueOf(Math.min(low.get(v), index.get(w))));
                    }
                }
                if (descended) continue;
                if (low.get(v).intValue() == index.get(v).intValue()) {   // component root
                    List<String> c = new ArrayList<String>();
                    String x;
                    do { x = comp.pop(); onStack.remove(x); c.add(x); } while (!x.equals(v));
                    out.add(c);
                }
                dfs.pop(); iters.pop();
                if (!dfs.isEmpty()) {
                    String parent = dfs.peek();
                    low.put(parent, Integer.valueOf(Math.min(low.get(parent), low.get(v))));
                }
            }
        }
        return out;
    }

    // =========================================================================
    // Per-unit forward path-length fixpoint
    // =========================================================================

    private static Unit buildUnit(Program program, Method method, int argc, int n,
            boolean nonVoid, ClpPlContext context, CyclicityEffects.Summary cycEffects,
            String functor, CallTargetResolver resolver) {
        try {
            CFG cfg = method.getCfg();
            BasicBlock entry = method.getStartBlock() != null
                    ? method.getStartBlock()
                    : (cfg.getBlocks().isEmpty() ? null : cfg.getBlocks().get(0));
            if (entry == null) return null;
            BytecodeSharingAnalysis.Result sharing =
                    SharingCyclicityMemo.sharing(method, argc, context, cycEffects);
            // Whole-program acyclic-heap discharge (mirrors ItsExporter): with no cycle
            // built anywhere, the callee's reference inputs are acyclic, so a getfield
            // accessor's summary carries the strict spine decrease (result ≤ arg − 1).
            // Without this a traversal whose advance routes through a synthetic accessor
            // (javac's access$NNN nested-field bridge — LinkedList.find/equals) composes a
            // non-strict call and stays unrankable.
            Set<Integer> ncInputs = context.nonCyclicInputs();
            if (!cycEffects.buildsCyclicHeap) {
                ncInputs = new LinkedHashSet<Integer>(ncInputs);
                ncInputs.addAll(ClpPlExporter.referenceInputLocals(method));
            }
            BytecodeCyclicityAnalysis.Result cyclicity =
                    SharingCyclicityMemo.cyclicity(method, argc, context, ncInputs, sharing, cycEffects);
            BytecodeTypeAnalysis.Result typing = SharingCyclicityMemo.typing(method, argc, cycEffects);
            Map<BasicBlock, Integer> stackAt = PolyClpRelationBuilder.stackDepths(cfg, entry, typing);
            Set<BasicBlock> loopHeads = PolyClpRelationBuilder.blocksOnCycle(cfg);
            Map<BasicBlock, Vn> entryVn = valueNumbering(cfg, entry, n, stackAt);
            return new Unit(method, functor, argc, n, nonVoid, cyclicity, sharing, typing,
                    entry, stackAt, loopHeads, entryVn);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Forward fixpoint over the method body → summary {@code PL_{argc,0→n,so_c}}. */
    private static PLPolyhedron unitSummary(Unit u, Map<String, PLPolyhedron> table,
            CallTargetResolver resolver, CyclicityEffects.Summary cycEffects) {
        return unitSummary(u, table, resolver, cycEffects, null);
    }

    /** As {@link #unitSummary(Unit, Map, CallTargetResolver, CyclicityEffects.Summary)}, but
     *  invokes {@code obs} at each call site (Plan A pre-call capture); {@code obs == null}
     *  reproduces the hot-path build exactly. */
    private static PLPolyhedron unitSummary(Unit u, Map<String, PLPolyhedron> table,
            CallTargetResolver resolver, CyclicityEffects.Summary cycEffects, CallObserver obs) {
        CFG cfg = u.method.getCfg();
        // Disposal invariant: every value held in `in` is a DISTINCT object — no two
        // slots, and not the currently-running block input, share native backing. A slot
        // only ever receives a fresh lattice result (join/widen) or an explicit copy().
        // That is what lets us dispose() a superseded slot value the instant it is
        // replaced, and dispose the whole map once at the end, without ever dangling a
        // polyhedron another owner still references. Apron has no GC of its own, so at
        // whole-jar scale these per-block intermediates must be freed deterministically.
        Map<BasicBlock, PLPolyhedron> in = new LinkedHashMap<BasicBlock, PLPolyhedron>();
        in.put(u.entry, PLPolyhedron.entryRelation(u.argc, u.n));

        Deque<BasicBlock> wl = new ArrayDeque<BasicBlock>();
        wl.add(u.entry);
        int guard = 0;
        while (!wl.isEmpty() && guard++ < MAX_INNER) {
            BasicBlock b = wl.poll();
            PLPolyhedron inB = in.get(b);
            if (inB == null || u.stackAt.get(b) == null) continue;
            // applyBlock returns either a fresh state it built, or inB unchanged (empty
            // block / early frame bail). `outB == inB` therefore means "still the map's
            // value for b": it must not be freed here (b may be re-polled). A fresh outB
            // is a throwaway we own and free once it has been merged into every successor.
            PLPolyhedron outB = applyBlock(u, b, inB, table, resolver, cycEffects, obs);
            boolean outBStored = false;   // did outB itself become a slot value?
            boolean inBSuperseded = false; // a self-loop (s == b) replaced slot b's value
            for (BasicBlock s : cfg.successorsOf(b)) {
                if (u.stackAt.get(s) == null) continue;
                PLPolyhedron prev = in.get(s);
                if (prev == null) {
                    // First value for this slot. Give it a distinct object: hand over the
                    // (fresh) outB for one slot, copy() for any further empty slots.
                    if (!outBStored && outB != inB) { in.put(s, outB); outBStored = true; }
                    else in.put(s, outB.copy());
                    if (!wl.contains(s)) wl.add(s);
                } else {
                    PLPolyhedron merged;
                    if (u.loopHeads.contains(s)) {
                        PLPolyhedron j = prev.join(outB);
                        merged = prev.widen(j);
                        j.dispose();
                    } else {
                        merged = prev.join(outB);
                    }
                    if (!merged.leq(prev)) {
                        in.put(s, merged);
                        // prev == inB only on a self-loop (s == b); outB may still alias
                        // inB and be read by sibling successors, so defer that free.
                        if (prev == inB) inBSuperseded = true;
                        else prev.dispose();
                        if (!wl.contains(s)) wl.add(s);
                    } else {
                        merged.dispose();   // no growth; throwaway
                    }
                }
            }
            // Now safe to free the iteration's throwaways. If outB == inB these guards
            // collapse to at most one dispose (the second is skipped), so no double-free.
            if (inBSuperseded) inB.dispose();
            if (outB != inB && !outBStored) outB.dispose();
        }

        if (!wl.isEmpty()) {
            // Worklist not drained within MAX_INNER iterations → no fixpoint reached. The
            // per-block relations are a truncated (too-tight) under-approximation; building a
            // summary from them would be unsound (it can manufacture a false decrease). Fall
            // back to TOP: the body may change path lengths arbitrarily, so the caller proves
            // nothing from it (an honest UNKNOWN).
            for (PLPolyhedron p : in.values()) p.dispose();
            return PLPolyhedron.top(u.argc, 0, u.n, u.nonVoid ? 1 : 0);
        }

        // Summary = join over exit blocks of the body relation (Def 50).
        PLPolyhedron summary = PLPolyhedron.bottom(u.argc, 0, u.n, u.nonVoid ? 1 : 0);
        for (BasicBlock b : cfg.getBlocks()) {
            if (!cfg.successorsOf(b).isEmpty()) continue;   // not an exit
            PLPolyhedron inB = in.get(b);
            if (inB == null) continue;
            PLPolyhedron outB = applyBlock(u, b, inB, table, resolver, cycEffects);
            int mExit = outB.getSo();
            if (u.nonVoid && mExit < 1) {                   // value-returning exit must push
                if (outB != inB) outB.dispose();
                continue;
            }
            PLPolyhedron proj = outB.projectToBody(mExit - 1, u.nonVoid);
            PLPolyhedron joined = summary.join(proj);
            summary.dispose();                              // old accumulator throwaway
            proj.dispose();
            if (outB != inB) outB.dispose();
            summary = joined;
        }
        // Block-entry relations are no longer needed; the summary is independent of them
        // (it is a fresh bottom/join chain, never a value stored in `in`).
        for (PLPolyhedron p : in.values()) p.dispose();
        return summary;
    }

    /**
     * Plan A — closed-world numeric precondition capture for ONE caller.
     *
     * <p>Runs the caller's forward path-length fixpoint in its DEFAULT (worst-case-inputs)
     * context against the already-converged callee summary {@code table}, recording at each
     * in-program call site the precondition it imposes on its callee (the actuals' path
     * lengths, projected onto the callee's input locals via
     * {@link PLPolyhedron#projectActualsOntoInputs}). The per-block state ascends
     * monotonically, so JOINing every observation of a callee yields exactly the JOIN of the
     * <em>converged</em> site states — the convex hull of the values that callee is entered
     * with from this caller. Returns callee → that hull, or {@code null} if the caller is
     * unanalysable (its body could pass anything, so the orchestrator must taint, never
     * discharge). Only callees with single-slot (no {@code long}/{@code double}) parameters
     * are recorded, so the positional {@code li_j ← actual j} mapping is exact. Callees
     * outside {@code wanted} (tier-irrelevant: their sub-system reaches no cycle, so their
     * numeric entry could never be consulted) are not recorded, sparing their joins.
     */
    static Map<Method, PLPolyhedron> captureCallSitePreconditions(
            Program program, Method caller, int callerLocals,
            Map<String, PLPolyhedron> table, CyclicityEffects.Summary cycEffects,
            CallTargetResolver resolver, java.util.Set<Method> wanted) {
        int n = PolyClpRelationBuilder.maxLocals(caller, callerLocals);
        boolean nonVoid = !"void".equals(caller.getOutputType());
        String functor = "m_" + caller.functorBase() + ClpPlContext.DEFAULT.suffix();
        final Unit unit = buildUnit(program, caller, callerLocals, n, nonVoid,
                ClpPlContext.DEFAULT, cycEffects, functor, resolver);
        if (unit == null) return null;   // unanalysable caller → orchestrator taints its callees

        final Map<Method, PLPolyhedron> acc = new LinkedHashMap<Method, PLPolyhedron>();
        CallObserver obs = new CallObserver() {
            @Override public void observe(BasicBlock block, int instrIndex, CallInstruction call,
                    PLPolyhedron stateBeforeCall, int x, int argc) {
                Method callee = program.resolve(call.getImplementationClasses(),
                        call.getMethodName(), call.getSignature());
                if (callee == null || callee.isUnsupported()) return;   // external: no koat_init to guard
                if (!wanted.contains(callee)) return;   // tier-irrelevant: hull never consulted
                if (argc <= 0 || hasWideParam(callee.getSignature())) return;   // mapping not 1:1 — skip (sound)
                PLPolyhedron pre = stateBeforeCall.projectActualsOntoInputs(x, argc);
                PLPolyhedron prev = acc.get(callee);
                if (prev == null) { acc.put(callee, pre); return; }
                PLPolyhedron joined = prev.join(pre);
                acc.put(callee, joined);
                prev.dispose();
                pre.dispose();
            }
        };
        try {
            PLPolyhedron summary = unitSummary(unit, table, resolver, cycEffects, obs);
            summary.dispose();   // we only want the side-effect capture, not the summary
        } catch (RuntimeException ex) {
            for (PLPolyhedron p : acc.values()) p.dispose();
            return null;   // capture failed → treat caller as unanalysable
        }
        return acc;
    }

    /** Whether {@code signature}'s parameter list contains a {@code long} or {@code double}
     *  (a two-slot value), for which the positional actual→input-slot mapping is not 1:1. */
    static boolean hasWideParam(String signature) {
        if (signature == null) return false;
        int open = signature.indexOf('('), close = signature.indexOf(')');
        if (open < 0 || close <= open + 1) return false;
        for (String t : signature.substring(open + 1, close).split(",")) {
            String s = t.trim();
            if ("long".equals(s) || "double".equals(s)) return true;
        }
        return false;
    }

    /** Block transfer: compose denotations and {@code extend^PL} calls onto {@code state}. */
    /**
     * Composes {@code state} with the throwaway relation {@code op}, frees {@code op}
     * (always owned here) and the previous {@code state} (only when this loop produced
     * it, i.e. {@code ownState}), and returns the fresh composite. seqCompose copies
     * both operands, so neither is referenced by the result — disposing them is safe.
     */
    private static PLPolyhedron composeOwned(PLPolyhedron state, PLPolyhedron op, boolean ownState) {
        PLPolyhedron next = state.seqCompose(op);
        op.dispose();
        if (ownState) state.dispose();
        return next;
    }

    private static PLPolyhedron applyBlock(Unit u, BasicBlock b, PLPolyhedron state,
            Map<String, PLPolyhedron> table, CallTargetResolver resolver,
            CyclicityEffects.Summary cycEffects) {
        return applyBlock(u, b, state, table, resolver, cycEffects, null);
    }

    private static PLPolyhedron applyBlock(Unit u, BasicBlock b, PLPolyhedron state,
            Map<String, PLPolyhedron> table, CallTargetResolver resolver,
            CyclicityEffects.Summary cycEffects, CallObserver obs) {
        int m = state.getSo();
        Vn entry = u.entryVn.get(b);
        Vn vn = entry != null ? entry.copy() : new Vn(u.n, m);
        List<BytecodeInstruction> instrs = b.getInstructions();
        // Each instruction composes the running state with a freshly-built relation,
        // producing a new state and leaving the previous one and the relation operand
        // as owned throwaways. Free their native backing eagerly (Apron has no GC of
        // its own) so a long block doesn't pile up thousands of dead polyhedra. The
        // initial `state` is the caller's block-entry value (held in the `in` map), so
        // it is never disposed here — only states this loop itself produced.
        boolean ownState = false;
        for (int i = 0; i < instrs.size(); i++) {
            BytecodeInstruction instr = instrs.get(i);
            if (instr instanceof CallInstruction) {
                CallInstruction call = (CallInstruction) instr;
                int p = call.getParameterCount();
                int argc = call.getActualCount();         // p (+1 receiver unless static)
                int x = m - argc;
                if (x < 0) return state;   // malformed frame: bail (sound: stops here)
                // Plan A: record the precondition this site imposes on its callee, from the
                // pre-call state (actuals at so_x … so_{x+argc-1}). Inert on the hot path.
                if (obs != null) obs.observe(b, i, call, state, x, argc);
                boolean cNonVoid = !"void".equals(call.getReturnType());
                int csc = cNonVoid ? 1 : 0;

                List<String> resolverArgs = new ArrayList<String>();
                for (int k = 0; k < argc; k++) resolverArgs.add("S" + (x + k));
                CallTarget target = resolver.resolve(u.method, call, resolverArgs,
                        u.cyclicity.before(b, i), u.sharing.before(b, i));
                PLPolyhedron calleeSum = table.get(target.methodFunctor);
                boolean loadedCallee = calleeSum != null;
                // External JDK callee with no loaded body: use a hand-authored
                // library summary if recognised (keeps this fixpoint and the live
                // ITS path in agreement).
                if (calleeSum == null) calleeSum = JdkSummaries.summaryFor(call);

                // The precise extend^PL path (ExtendPL.of) is built around the
                // p+1 receiver+params shape (Def 44); for a static call (no receiver)
                // take the conservative branch — sound, result unconstrained.
                if (!call.isStatic() && calleeSum != null
                        && calleeSum.getLi() == p + 1 && calleeSum.getSo() == csc) {
                    // Precise extend with the callee body summary. Definite aliases
                    // (value numbering) let a modified param's growth reach the
                    // caller. A callee that mutates NO parameter
                    // ({@code mutated = ∅}) changes no caller-reachable heap, so
                    // every caller variable is preserved (US/UL fire fully — this is
                    // what keeps a surviving `new` reference's length across an inner
                    // call like `tail.append(other)`). When it does mutate params we
                    // take the sound worst case (all caller slots may share them, so
                    // US/UL are skipped) and rely on MSA-out/MLA-out for the
                    // definite aliases.
                    // Heap-mutation set, resolution-guarded (audit S2): the bare-name
                    // merged fixpoint set covers a LOADED target; an external callee
                    // with a recognised JDK summary gets the JDK whitelist instead
                    // (a loaded homonym's effects are no over-approximation of it).
                    Set<Integer> modified;
                    if (loadedCallee) {
                        modified = modifiedParams(cycEffects, call.getMethodName(), p);
                    } else {
                        Set<Integer> jdk = JdkSummaries.modifiedParams(call);
                        modified = jdk != null ? jdk : allBelow(p + 1);
                    }
                    Map<Integer, Integer> stackAliases = vn.stackAliases(x, p);
                    Map<Integer, Integer> localAliases = vn.localAliases(x, p);
                    Set<Integer> stackShares = modified.isEmpty() ? NONE : allBelow(x);
                    Set<Integer> localShares = modified.isEmpty() ? NONE : allBelow(u.n);
                    PLPolyhedron callT = ExtendPL.of(u.n, x, p, calleeSum, modified,
                            stackShares, localShares, stackAliases, localAliases);
                    state = composeOwned(state, callT, ownState); ownState = true;
                } else {
                    // Unknown callee (or a static call): conservative extend (result
                    // unconstrained). `pEff` makes extend^PL consume exactly `argc`
                    // actuals (argc = pEff+1) for both the virtual and static shapes.
                    int pEff = argc - 1;
                    PLPolyhedron callT = ExtendPL.of(u.n, x, pEff,
                            PLPolyhedron.top(argc, 0, 0, csc));
                    state = composeOwned(state, callT, ownState); ownState = true;
                }
                m = x + csc;
            } else {
                // No constant-local folding here: summaries are a separate concern
                // (the opt-in extend^PL path), and folding is only needed to rank
                // the main builder's loop relations.
                PLPolyhedron d = PolyClpRelationBuilder.denot(b, instr, i, u.n, m, true,
                        u.cyclicity, u.sharing, u.typing, null);
                state = composeOwned(state, d, ownState); ownState = true;
                m = d.getSo();
            }
            vn.apply(instr);
        }
        return state;
    }

    /**
     * The callee summary functors {@code unitSummary} can read from {@code table}
     * for this unit — its outgoing edges in the call-summary dependency graph. Used
     * to drive the chaotic outer fixpoint: only re-run a unit when one of these
     * changed. Scanned statically over <em>every</em> CFG block (a superset of the
     * polyhedrally-reachable ones, which only grow as callee summaries rise from ⊥),
     * so no real dependency is ever missed — over-approximating is sound (it merely
     * re-runs a unit that would have been a no-op). The stack height {@code m} is
     * threaded exactly as {@link #applyBlock} does (block-entry depth from
     * {@code stackAt}, then per-instruction), so each call resolves to the same
     * context functor it will at run time. Returns {@code null} if the scan cannot
     * be completed — the caller then treats the unit as depending on everything.
     */
    private static Set<String> collectDeps(Unit u, CallTargetResolver resolver, boolean fanOut) {
        try {
            CFG cfg = u.method.getCfg();
            Set<String> deps = new LinkedHashSet<String>();
            for (BasicBlock b : cfg.getBlocks()) {
                if (u.stackAt.get(b) == null) continue;   // typing-unreachable block
                List<BytecodeInstruction> instrs = b.getInstructions();
                for (int i = 0; i < instrs.size(); i++) {
                    if (!(instrs.get(i) instanceof CallInstruction)) continue;
                    CallInstruction call = (CallInstruction) instrs.get(i);
                    // Only the call's operand-stack height is needed to resolve its target at
                    // the right depth. Read it directly from the Kildall typing frame — the
                    // single authoritative stack-depth source the exporters already use
                    // (TypeFrame.stackCount, cat-2 collapsed) — instead of threading it by
                    // building a path-length denotation per instruction. That former scan
                    // allocated (and discarded) a wide native polyhedron for every bytecode of
                    // every (method, context) unit, which both dominated setup time and flooded
                    // native RSS to gigabytes before the fixpoint even began.
                    BytecodeTypeAnalysis.TypeFrame tf = u.typing.before(b, i);
                    if (tf == null) return null;   // cannot place the frame → depend on everything (sound)
                    int x = tf.stackCount() - call.getActualCount();
                    if (x < 0) break;   // malformed frame: applyBlock bails here too
                    List<String> resolverArgs = new ArrayList<String>();
                    for (int k = 0; k < call.getActualCount(); k++) resolverArgs.add("S" + (x + k));
                    if (fanOut) {
                        // ITS-edge-faithful fan-out (CHA dispatch, mirrors PolyItsEmitter):
                        // used only for the streamed-export build ORDER, never for the
                        // fixpoint wake-up graph (which must mirror what unitSummary READS
                        // — the single resolve target's summary, line ~679).
                        for (CallTarget t : resolver.resolveAll(u.method, call, resolverArgs,
                                u.cyclicity.before(b, i), u.sharing.before(b, i))) {
                            deps.add(t.methodFunctor);
                        }
                    } else {
                        CallTarget target = resolver.resolve(u.method, call, resolverArgs,
                                u.cyclicity.before(b, i), u.sharing.before(b, i));
                        deps.add(target.methodFunctor);
                    }
                }
            }
            return deps;
        } catch (RuntimeException ex) {
            return null;   // be conservative: caller makes this unit depend on everything
        }
    }

    // =========================================================================
    // Cross-block value numbering (definite aliases for extend^PL)
    // =========================================================================

    /**
     * Computes the value-name state at the entry of every block by a forward walk:
     * names are threaded across an edge only when the successor has a <em>single
     * predecessor</em> (no control-flow join is crossed, so equal names are
     * definite aliases). At a join the successor's slots get fresh, distinct names.
     */
    static Map<BasicBlock, Vn> valueNumbering(CFG cfg, BasicBlock entry,
            int n, Map<BasicBlock, Integer> stackAt) {
        Map<BasicBlock, Integer> predCount = new HashMap<BasicBlock, Integer>();
        for (BasicBlock b : cfg.getBlocks()) {
            for (BasicBlock s : cfg.successorsOf(b)) {
                Integer c = predCount.get(s);
                predCount.put(s, Integer.valueOf(c == null ? 1 : c + 1));
            }
        }
        int[] counter = {0};
        Map<BasicBlock, Vn> entryVn = new HashMap<BasicBlock, Vn>();
        entryVn.put(entry, Vn.params(n, counter));

        Deque<BasicBlock> q = new ArrayDeque<BasicBlock>();
        Set<BasicBlock> seen = new HashSet<BasicBlock>();
        q.add(entry); seen.add(entry);
        while (!q.isEmpty()) {
            BasicBlock b = q.poll();
            Vn in = entryVn.get(b);
            if (in == null) continue;
            Vn exit = in.copy();
            for (BytecodeInstruction instr : b.getInstructions()) exit.apply(instr);
            for (BasicBlock s : cfg.successorsOf(b)) {
                if (!entryVn.containsKey(s)) {
                    int pc = predCount.containsKey(s) ? predCount.get(s).intValue() : 1;
                    int sd = stackAt.containsKey(s) ? stackAt.get(s).intValue() : exit.stack.size();
                    entryVn.put(s, pc == 1 ? exit.copy() : Vn.fresh(n, sd, counter));
                }
                if (seen.add(s)) q.add(s);
            }
        }
        return entryVn;
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    /**
     * Callee params the callee may mutate (its reachable HEAP), keyed by callee
     * name; {@code null} summary ⇒ conservatively all {@code 0..p}. Package-visible
     * so the builder's clause-(5) extend^PL uses the same heap-mutation set as the
     * summary fixpoint (a {@code putfield} on a parameter, NOT a local {@code store},
     * is what grows a caller-shared structure — Example 2 {@code Sharing.expand}).
     */
    static Set<Integer> modifiedParams(CyclicityEffects.Summary cyc,
            String calleeName, int p) {
        Set<Integer> mutated = cyc != null ? cyc.mutated.get(calleeName) : null;
        if (mutated == null) {
            Set<Integer> all = new HashSet<Integer>();
            for (int k = 0; k <= p; k++) all.add(Integer.valueOf(k));
            return all;
        }
        return mutated;
    }

    private static final Set<Integer> NONE = java.util.Collections.<Integer>emptySet();

    /** {@code {0, 1, …, hi-1}} — the conservative "may share a modified param" set. */
    private static Set<Integer> allBelow(int hi) {
        Set<Integer> s = new HashSet<Integer>();
        for (int i = 0; i < hi; i++) s.add(Integer.valueOf(i));
        return s;
    }

    /**
     * Value-numbering frame: a symbolic name per local and per stack slot, threaded
     * through straight-line code so that two slots holding the same value share a
     * name (a {@code dup}, a re-{@code load}). Two slots with equal names are
     * definite aliases.
     */
    static final class Vn {
        final String[] locals;
        final List<String> stack;
        final int[] counter;

        private Vn(String[] locals, List<String> stack, int[] counter) {
            this.locals = locals; this.stack = stack; this.counter = counter;
        }

        /** Block-local fallback frame (no carried names): all slots distinct. */
        Vn(int n, int m) {
            this.counter = new int[]{0};
            this.locals = new String[n];
            for (int j = 0; j < n; j++) locals[j] = "z" + j;
            this.stack = new ArrayList<String>();
            for (int k = 0; k < m; k++) stack.add("y" + k);
        }

        static Vn params(int n, int[] counter) {
            String[] l = new String[n];
            for (int j = 0; j < n; j++) l[j] = "a" + j;
            return new Vn(l, new ArrayList<String>(), counter);
        }

        static Vn fresh(int n, int m, int[] counter) {
            String[] l = new String[n];
            for (int j = 0; j < n; j++) l[j] = "v" + (counter[0]++);
            List<String> s = new ArrayList<String>();
            for (int k = 0; k < m; k++) s.add("v" + (counter[0]++));
            return new Vn(l, s, counter);
        }

        Vn copy() {
            return new Vn(locals.clone(), new ArrayList<String>(stack), counter);
        }

        private String fresh() { return "v" + (counter[0]++); }
        private String pop() { return stack.isEmpty() ? fresh() : stack.remove(stack.size() - 1); }
        private void push(String s) { stack.add(s); }
        private String peek() { return stack.isEmpty() ? null : stack.get(stack.size() - 1); }

        /** caller stack index i (i &lt; x) → callee param k it definitely aliases. */
        Map<Integer, Integer> stackAliases(int x, int p) {
            Map<Integer, Integer> r = new LinkedHashMap<Integer, Integer>();
            for (int i = 0; i < x && i < stack.size(); i++) {
                for (int k = 0; k <= p; k++) {
                    int ai = x + k;
                    if (ai < stack.size() && stack.get(i).equals(stack.get(ai))) {
                        r.put(Integer.valueOf(i), Integer.valueOf(k));
                        break;
                    }
                }
            }
            return r;
        }

        /** caller local index i → callee param k it definitely aliases. */
        Map<Integer, Integer> localAliases(int x, int p) {
            Map<Integer, Integer> r = new LinkedHashMap<Integer, Integer>();
            for (int i = 0; i < locals.length; i++) {
                for (int k = 0; k <= p; k++) {
                    int ai = x + k;
                    if (ai < stack.size() && locals[i].equals(stack.get(ai))) {
                        r.put(Integer.valueOf(i), Integer.valueOf(k));
                        break;
                    }
                }
            }
            return r;
        }

        void apply(BytecodeInstruction instr) {
            if (instr instanceof LoadInstruction) {
                int idx = ((LoadInstruction) instr).getIndex();
                push(idx >= 0 && idx < locals.length ? locals[idx] : fresh());
            } else if (instr instanceof StoreInstruction) {
                int idx = ((StoreInstruction) instr).getIndex();
                String v = pop();
                if (idx >= 0 && idx < locals.length) locals[idx] = v;
            } else if (instr instanceof NewInstruction || instr instanceof ConstInstruction) {
                push(fresh());
            } else if (instr instanceof CatchInstruction) {
                stack.clear();          // handler entry: stack = [exception]
                push(fresh());
            } else if (instr instanceof DupInstruction) {
                String t = peek();
                push(t != null ? t : fresh());
            } else if (instr instanceof NegInstruction || instr instanceof OpaqueUnaryInstruction) {
                pop(); push(fresh());
            } else if (instr instanceof StackShuffleInstruction) {
                // element permutation on the List-backed value-id stack (top = last).
                int[] src = StackShuffleInstruction.outputSources(
                        ((StackShuffleInstruction) instr).getKind(), stack.size());
                List<String> in = new ArrayList<String>(stack);
                stack.clear();
                for (int j : src) stack.add(j >= 0 && j < in.size() ? in.get(j) : fresh());
            } else if (instr instanceof PopInstruction) {
                int cnt = ((PopInstruction) instr).getCount();
                for (int c = 0; c < cnt; c++) pop();
            } else if (instr instanceof GetFieldInstruction) {
                pop(); push(fresh());
            } else if (instr instanceof PutFieldInstruction) {
                pop(); pop();
            } else if (instr instanceof AddInstruction || instr instanceof SubInstruction || instr instanceof MulInstruction || instr instanceof DivInstruction || instr instanceof ShlInstruction || instr instanceof ShrInstruction || instr instanceof OpaqueIntOpInstruction) {
                pop(); pop(); push(fresh());
            } else if (instr instanceof IncInstruction) {
                int idx = ((IncInstruction) instr).getIndex();
                if (idx >= 0 && idx < locals.length) locals[idx] = fresh();
            } else if (instr instanceof IfEqOfTypeInstruction
                    || instr instanceof IfNeOfTypeInstruction) {
                pop();
            } else if (instr instanceof IfCmpInstruction) {
                pop(); pop();
            } else if (instr instanceof ArrayLengthInstruction) {
                pop(); push(fresh());
            } else if (instr instanceof NewArrayInstruction) {
                for (int d = 0; d < ((NewArrayInstruction) instr).getDimensions(); d++) pop();
                push(fresh());
            } else if (instr instanceof ArrayLoadInstruction) {
                pop(); pop(); push(fresh());
            } else if (instr instanceof ArrayStoreInstruction) {
                pop(); pop(); pop();
            } else if (instr instanceof GetStaticInstruction) {
                push(fresh());
            } else if (instr instanceof PutStaticInstruction) {
                pop();
            } else if (instr instanceof CallInstruction) {
                CallInstruction call = (CallInstruction) instr;
                for (int k = 0; k < call.getActualCount(); k++) pop();
                if (!"void".equals(call.getReturnType())) push(fresh());
            }
        }
    }
}
