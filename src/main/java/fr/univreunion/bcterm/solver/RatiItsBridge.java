package fr.univreunion.bcterm.solver;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.ItsLinearConstraint;
import fr.univreunion.bcterm.its.ItsLinearExpression;
import fr.univreunion.bcterm.its.ItsLocation;
import fr.univreunion.bcterm.its.ItsTransition;

/**
 * Translates a BCTerm {@link IntegerTransitionSystem} into the equivalent RaTI ITS
 * ({@link fr.univreunion.rati.its.IntegerTransitionSystem}) <em>as an object</em>, so
 * the proof phase can hand RaTI the system directly via
 * {@link fr.univreunion.rati.rank.RankMain#proveExitCode(fr.univreunion.rati.its.IntegerTransitionSystem, String)}
 * instead of serialising it to KoAT text and re-parsing it (KoatPrinter → KoatParser).
 *
 * <h2>Verdict-neutrality (byte-identical to the fork)</h2>
 * The output is built to be the <em>exact same object</em> that
 * {@code KoatParser.parse(KoatPrinter.print(bcIts, startFunctor))} produces, so a proof
 * obtained through this bridge cannot drift from the forked / text path. Every step
 * mirrors a step of that round-trip:
 * <ul>
 *   <li>a synthetic {@code koat_init} start location with one identity rule into the real
 *       entry (KoatPrinter adds it because KoAT requires an entry with no in-edge);</li>
 *   <li>only the transitions reachable from {@code startFunctor} (KoatPrinter prunes);</li>
 *   <li>the uniform state-variable frame = the start location's formals (KoatPrinter's
 *       {@code (VAR …)});</li>
 *   <li>each location's formals taken from its own source side, a target-only sink sized
 *       generically from the frame (KoatParser's two passes);</li>
 *   <li>transitions in printed order (koat_init first, then {@code transitions()} filtered
 *       by reachability), so location/insertion order matches KoatParser exactly.</li>
 * </ul>
 * Linear expressions/constraints are copied structurally: BCTerm already stores them in
 * the normalised {@code lhs OP 0} form (OP ∈ {=, ≥, >}) that KoatParser reconstructs, and
 * {@code ItsLinearExpression.toString()} ↔ {@code KoatParser.parseExpr} preserve term
 * order, so a direct field copy equals the text round-trip.
 *
 * <p>The {@link ItsTransition#isSupported() supported} flag is preserved (the text format
 * cannot carry it — KoatPrinter emits no marker and KoatParser re-derives it only from
 * textual non-linearity). BCTerm's exporter never emits an unsupported transition today,
 * so this is byte-identical on every real input; on the latent case where one were emitted
 * the object path is strictly the sounder of the two (it keeps the UNKNOWN-forcing flag the
 * text round-trip would silently drop).
 */
public final class RatiItsBridge {

    private RatiItsBridge() {}

    /** The synthetic entry location KoatPrinter prepends (no in-edge, as KoAT requires). */
    public static final String INIT = "koat_init";

    /**
     * Builds the RaTI ITS reachable from {@code startFunctor}. The returned system's start
     * functor is {@link #INIT} — pass it as the {@code start} argument to RankMain.
     */
    public static fr.univreunion.rati.its.IntegerTransitionSystem toRati(
            IntegerTransitionSystem bc, String startFunctor) {
        return toRati(bc, startFunctor, java.util.Collections.<String>emptySet());
    }

    /**
     * As {@link #toRati(IntegerTransitionSystem, String)}, but stops the reachable-set
     * traversal at the entry functors in {@code cutEntries} — the entries of callees
     * already proved <em>unconditionally</em> terminating (the bottom-up summary order,
     * {@code -Dbcterm.bottomUpSummary}). The call edge into such a callee is kept (its
     * entry becomes a dangling target-only sink, trivially terminating), but the callee's
     * body — its locations and loops — is excluded, exactly as cTI's clause-(6) divergent
     * drop excludes a universally-terminating callee's divergent subsystem. Sound: a
     * proven-terminating callee can never cause the caller to diverge, so its body
     * contributes only rankable sub-SCCs the caller does not need re-ranked, and removing
     * them cannot turn a TERMINATES into UNKNOWN (it only shrinks the SCC set). This is the
     * relational-summary cut of TOPLAS2010 §7.3 applied at proof time. NOTE on precision
     * (recover111 audit): the caller's continuation edge carries the callee's
     * input→output summary (Def 51) only for a single-call block on an intraprocedural CFG
     * cycle — and, under {@code -Dbcterm.recursiveContSummary}, for the single-call blocks
     * of call-graph-recursive methods; every other continuation havocs the result slot. The
     * cut stays SOUND either way (havoc over-approximates), but where the summary is absent
     * a caller re-entering its recursion through a cut callee's return value loses the
     * relation a ranking would need.
     */
    /**
     * A translated RaTI ITS together with the per-transition exactness of its
     * source path-length block relation (see {@link ItsTransition#isExact()}),
     * keyed by RaTI transition object identity so a non-termination witness's
     * transitions can be classified. The synthetic {@code koat_init} entry rule is
     * absent from the map (it is the input-freedom entry, allowed by the
     * realizability check on the witness stem).
     */
    public static final class Tagged {
        public final fr.univreunion.rati.its.IntegerTransitionSystem its;
        public final java.util.Map<fr.univreunion.rati.its.ItsTransition, Boolean> exact;
        Tagged(fr.univreunion.rati.its.IntegerTransitionSystem its,
               java.util.Map<fr.univreunion.rati.its.ItsTransition, Boolean> exact) {
            this.its = its;
            this.exact = exact;
        }
    }

    public static fr.univreunion.rati.its.IntegerTransitionSystem toRati(
            IntegerTransitionSystem bc, String startFunctor, Set<String> cutEntries) {
        return toRati(bc, startFunctor, cutEntries, null);
    }

    /** As {@link #toRati(IntegerTransitionSystem, String, Set)}, also returning the
     *  per-transition exactness map (RaTI transition identity → EXACT). */
    public static Tagged toRatiTagged(
            IntegerTransitionSystem bc, String startFunctor, Set<String> cutEntries) {
        java.util.Map<fr.univreunion.rati.its.ItsTransition, Boolean> exact =
                new java.util.IdentityHashMap<fr.univreunion.rati.its.ItsTransition, Boolean>();
        fr.univreunion.rati.its.IntegerTransitionSystem its =
                toRati(bc, startFunctor, cutEntries, exact);
        return new Tagged(its, exact);
    }

    private static fr.univreunion.rati.its.IntegerTransitionSystem toRati(
            IntegerTransitionSystem bc, String startFunctor, Set<String> cutEntries,
            java.util.Map<fr.univreunion.rati.its.ItsTransition, Boolean> exactOut) {
        Set<String> reachable = reachableFrom(bc, startFunctor, cutEntries);
        List<String> stateVars = stateVariables(bc, startFunctor);

        // The reachable transitions in printed order = the order KoatParser reads them.
        List<ItsTransition> rules = new ArrayList<ItsTransition>();
        for (ItsTransition t : bc.transitions()) {
            if (reachable.contains(t.source().name())) rules.add(t);
        }

        // Formals exactly as KoatParser derives them: pass 1 from source sides (koat_init
        // first, then each rule's source; first occurrence wins), pass 2 sizes any
        // target-only sink generically from the frame.
        Map<String, List<String>> formals = new LinkedHashMap<String, List<String>>();
        formals.put(INIT, stateVars);
        for (ItsTransition t : rules) {
            if (!formals.containsKey(t.source().name())) {
                formals.put(t.source().name(), t.source().variables());
            }
        }
        sinkFormals(formals, startFunctor, stateVars.size(), stateVars);
        for (ItsTransition t : rules) {
            sinkFormals(formals, t.target().name(), t.updates().size(), stateVars);
        }

        // Locations, then transitions in printed order (koat_init rule first). addTransition
        // registers source-then-target, so the ITS's location order matches KoatParser.
        Map<String, fr.univreunion.rati.its.ItsLocation> locs =
                new LinkedHashMap<String, fr.univreunion.rati.its.ItsLocation>();
        for (Map.Entry<String, List<String>> e : formals.entrySet()) {
            locs.put(e.getKey(), new fr.univreunion.rati.its.ItsLocation(
                    e.getKey(), new ArrayList<String>(e.getValue())));
        }

        fr.univreunion.rati.its.IntegerTransitionSystem out =
                new fr.univreunion.rati.its.IntegerTransitionSystem("parsed", INIT);

        // koat_init(args) -> startFunctor(args): identity updates over the frame, no guard.
        List<fr.univreunion.rati.its.ItsLinearExpression> initUpd =
                new ArrayList<fr.univreunion.rati.its.ItsLinearExpression>();
        for (String v : stateVars) initUpd.add(fr.univreunion.rati.its.ItsLinearExpression.variable(v));
        out.addTransition(new fr.univreunion.rati.its.ItsTransition(
                locs.get(INIT), locs.get(startFunctor),
                new ArrayList<fr.univreunion.rati.its.ItsLinearConstraint>(), initUpd));

        for (ItsTransition t : rules) {
            fr.univreunion.rati.its.ItsLocation src = locs.get(t.source().name());
            fr.univreunion.rati.its.ItsLocation tgt = locs.get(t.target().name());
            List<fr.univreunion.rati.its.ItsLinearConstraint> guard = guard(t.constraints());
            fr.univreunion.rati.its.ItsTransition rt;
            if (t.isSupported()) {
                List<fr.univreunion.rati.its.ItsLinearExpression> updates =
                        new ArrayList<fr.univreunion.rati.its.ItsLinearExpression>();
                for (ItsLinearExpression e : t.updates()) updates.add(expr(e));
                rt = new fr.univreunion.rati.its.ItsTransition(src, tgt, guard, updates);
            } else {
                // Mirror KoatParser's unsupported encoding: identity updates, unit cost.
                rt = new fr.univreunion.rati.its.ItsTransition(src, tgt, guard, 1, false);
            }
            out.addTransition(rt);
            // An unsupported transition is never faithful (identity updates drop the
            // real relation), so it can only be LOSSY regardless of the block tag.
            if (exactOut != null) exactOut.put(rt, t.isSupported() && t.isExact());
        }
        return out;
    }

    /** Sizes a target-only location's formals from the frame (KoatParser's sink pass). */
    private static void sinkFormals(Map<String, List<String>> formals, String name,
            int arity, List<String> frame) {
        if (formals.containsKey(name)) return;
        List<String> generic = new ArrayList<String>();
        for (int k = 0; k < arity; k++) generic.add(k < frame.size() ? frame.get(k) : "v" + k);
        formals.put(name, generic);
    }

    private static List<fr.univreunion.rati.its.ItsLinearConstraint> guard(
            List<ItsLinearConstraint> cs) {
        List<fr.univreunion.rati.its.ItsLinearConstraint> out =
                new ArrayList<fr.univreunion.rati.its.ItsLinearConstraint>();
        for (ItsLinearConstraint c : cs) {
            out.add(new fr.univreunion.rati.its.ItsLinearConstraint(expr(c.lhs()), op(c.op())));
        }
        return out;
    }

    private static fr.univreunion.rati.its.ItsLinearConstraint.Op op(ItsLinearConstraint.Op op) {
        switch (op) {
            case EQ: return fr.univreunion.rati.its.ItsLinearConstraint.Op.EQ;
            case GE: return fr.univreunion.rati.its.ItsLinearConstraint.Op.GE;
            case GT: return fr.univreunion.rati.its.ItsLinearConstraint.Op.GT;
            default: throw new IllegalStateException("unknown op " + op);
        }
    }

    /** Copies a linear expression term-for-term (insertion order preserved). */
    private static fr.univreunion.rati.its.ItsLinearExpression expr(ItsLinearExpression e) {
        fr.univreunion.rati.its.ItsLinearExpression.Builder b =
                new fr.univreunion.rati.its.ItsLinearExpression.Builder();
        for (Map.Entry<String, Long> term : e.coefficients().entrySet()) {
            b.addTerm(term.getKey(), term.getValue());
        }
        b.addConstant(e.constant());
        return b.build();
    }

    /** Location names reachable from {@code start} by following transitions (cf. KoatPrinter). */
    private static Set<String> reachableFrom(IntegerTransitionSystem its, String start) {
        return reachableFrom(its, start, java.util.Collections.<String>emptySet());
    }

    /**
     * As {@link #reachableFrom(IntegerTransitionSystem, String)}, but does not traverse
     * <em>into</em> any functor in {@code cut}: a transition to a cut functor is followed
     * no further (the cut functor is added so it remains a sized target-only sink, but its
     * own outgoing edges — the callee body — are never explored). With an empty cut this is
     * identical to the unparameterised form, hence byte-identical on the default path.
     */
    private static Set<String> reachableFrom(IntegerTransitionSystem its, String start, Set<String> cut) {
        Map<String, List<ItsTransition>> bySource = new LinkedHashMap<String, List<ItsTransition>>();
        for (ItsTransition t : its.transitions()) {
            List<ItsTransition> out = bySource.get(t.source().name());
            if (out == null) { out = new ArrayList<ItsTransition>(); bySource.put(t.source().name(), out); }
            out.add(t);
        }
        Set<String> seen = new LinkedHashSet<String>();
        Deque<String> q = new ArrayDeque<String>();
        seen.add(start);
        q.add(start);
        while (!q.isEmpty()) {
            String cur = q.poll();
            if (cut.contains(cur) && !cur.equals(start)) continue;   // sink: do not enter the callee body
            List<ItsTransition> out = bySource.get(cur);
            if (out == null) continue;
            for (ItsTransition t : out) if (seen.add(t.target().name())) q.add(t.target().name());
        }
        return seen;
    }

    /** The uniform frame = the start location's formals, else the first non-empty (cf. KoatPrinter). */
    private static List<String> stateVariables(IntegerTransitionSystem its, String start) {
        ItsLocation s = its.location(start);
        if (s != null && !s.variables().isEmpty()) return s.variables();
        for (ItsLocation l : its.locations()) {
            if (!l.variables().isEmpty()) return l.variables();
        }
        return new ArrayList<String>();
    }
}
