package fr.univreunion.bcterm.solver;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import apron.Abstract1;
import apron.ApronException;
import apron.Environment;
import apron.Lincons1;
import apron.Linexpr1;
import apron.Linterm1;
import apron.Manager;
import apron.MpqScalar;
import apron.Polka;

import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.ItsLinearConstraint;
import fr.univreunion.bcterm.its.ItsLinearExpression;
import fr.univreunion.bcterm.its.ItsTransition;
import fr.univreunion.bcterm.its.ItsVars;

/**
 * Read-only domain guard for the affine CLP(PL) backend (cTI), living entirely in
 * the prover layer: it inspects an already-built {@link IntegerTransitionSystem}
 * (it does <em>not</em> touch the analysis/export) and decides whether a method's
 * recursion could carry a <em>negative</em> integer value.
 *
 * <p>The affine backend's level mapping is established over a non-negative domain
 * (its CLP(N) setting — the reference path-lengths of Spoto-Mesnard-Payet
 * TOPLAS 2010 are {@code ≥ 0}, Def 36). BCTerm additionally models integer locals
 * by value (Def 24, {@code len(i) = i}), which can be negative — outside that
 * domain. So when a method's recursion can be negative, the portfolio confines the
 * affine backend and lets the in-house provers' verdict stand (UNKNOWN).
 *
 * <p>The check is a sound over-approximation: a transition is examined when it
 * lies on a cycle reachable from the method's entry, and the guard is raised when
 * its relation admits a point with some constrained variable {@code < 0}. Raising
 * it only costs precision (the affine verdict is not taken); it never widens the
 * domain.
 */
public final class NegativeRecursionGuard {

    // Per-thread manager: NewPolka is reentrant only with one manager per thread.
    private static final ThreadLocal<Manager> MGR_TL =
            ThreadLocal.withInitial(() -> new Polka(false));

    private static Manager mgr() { return MGR_TL.get(); }

    private NegativeRecursionGuard() {}

    /**
     * @return {@code true} if some cyclic transition reachable from
     *         {@code entryFunctor} admits a negative value on a constrained
     *         variable — i.e. the recursion lies outside the affine backend's
     *         non-negative domain, so the portfolio does not take an affine-only
     *         TERMINATES. A {@code null} entry (no ITS body) is treated
     *         conservatively as {@code true}.
     */
    public static boolean mayRecurseNegative(IntegerTransitionSystem its, String entryFunctor) {
        if (its == null || entryFunctor == null) return true;

        // Location successor graph.
        Map<String, Set<String>> succ = new LinkedHashMap<String, Set<String>>();
        for (ItsTransition t : its.transitions()) {
            succ.computeIfAbsent(t.source().name(), k -> new LinkedHashSet<String>())
                .add(t.target().name());
        }
        Set<String> reachable = reach(succ, entryFunctor);

        for (ItsTransition t : its.transitions()) {
            String s = t.source().name();
            String g = t.target().name();
            if (!reachable.contains(s)) continue;            // not part of this method's run
            if (!reaches(succ, g, s)) continue;              // edge s→g not on a cycle
            if (guardAllowsNegative(t.constraints())) return true;
        }
        return false;
    }

    /** Locations reachable from {@code start} (inclusive). */
    private static Set<String> reach(Map<String, Set<String>> succ, String start) {
        Set<String> seen = new LinkedHashSet<String>();
        Deque<String> q = new ArrayDeque<String>();
        seen.add(start); q.add(start);
        while (!q.isEmpty()) {
            for (String n : succ.getOrDefault(q.poll(), java.util.Collections.<String>emptySet())) {
                if (seen.add(n)) q.add(n);
            }
        }
        return seen;
    }

    /** Whether {@code to} is reachable from {@code from} (so an edge into {@code from} closes a cycle). */
    private static boolean reaches(Map<String, Set<String>> succ, String from, String to) {
        Set<String> seen = new LinkedHashSet<String>();
        Deque<String> q = new ArrayDeque<String>();
        seen.add(from); q.add(from);
        while (!q.isEmpty()) {
            String cur = q.poll();
            if (cur.equals(to)) return true;
            for (String n : succ.getOrDefault(cur, java.util.Collections.<String>emptySet())) {
                if (seen.add(n)) q.add(n);
            }
        }
        return false;
    }

    /**
     * Whether the relation defined by {@code guard} has a point with some
     * constrained variable {@code < 0}. An infeasible guard (empty polyhedron)
     * vacuously keeps every variable {@code ≥ 0}, so it is not flagged.
     */
    private static boolean guardAllowsNegative(List<ItsLinearConstraint> guard) {
        if (guard == null || guard.isEmpty()) return false;   // no relation pins anything < 0
        Set<String> vars = new LinkedHashSet<String>();
        for (ItsLinearConstraint c : guard) vars.addAll(c.lhs().variables());
        if (vars.isEmpty()) return false;
        try {
            String[] names = vars.toArray(new String[0]);
            Environment env = new Environment(new String[0], names);
            Abstract1 a = new Abstract1(mgr(), env);
            for (ItsLinearConstraint c : guard) a = a.meetCopy(mgr(), toLincons(env, c));
            if (a.isBottom(mgr())) return false;                // infeasible: no real negative state
            for (String v : names) {
                // Only the INPUT arguments (LIk / SIk) are the predicate arguments the
                // affine level mapping ranks at each recursive call; an output/temporary
                // (LOk / SOk) may be transiently negative without breaking the measure
                // (its negativity, if carried, resurfaces as the next call's input).
                if (!isInputVar(v)) continue;
                // v >= 0 entailed?  If not, the relation admits v < 0.
                Lincons1 nonNeg = new Lincons1(Lincons1.SUPEQ, new Linexpr1(env,
                        new Linterm1[]{new Linterm1(v, new MpqScalar(1))}, new MpqScalar(0)));
                if (!a.satisfy(mgr(), nonNeg)) return true;
            }
            return false;
        } catch (ApronException e) {
            return true;   // cannot decide → conservative (affine verdict not taken)
        }
    }

    /** An input state argument {@code LIk}/{@code SIk} (vs an output/next {@code LOk}/{@code SOk}). */
    private static boolean isInputVar(String v) {
        return ItsVars.isInput(v);
    }

    /** Builds the Apron constraint {@code lhs OP 0} from an ITS guard atom. */
    private static Lincons1 toLincons(Environment env, ItsLinearConstraint c) {
        ItsLinearExpression lhs = c.lhs();
        Linterm1[] terms = new Linterm1[lhs.variables().size()];
        int i = 0;
        for (String v : lhs.variables()) {
            terms[i++] = new Linterm1(v, new MpqScalar(java.math.BigInteger.valueOf(lhs.coefficient(v))));
        }
        Linexpr1 e = new Linexpr1(env, terms, new MpqScalar(java.math.BigInteger.valueOf(lhs.constant())));
        int kind = c.op() == ItsLinearConstraint.Op.EQ ? Lincons1.EQ
                 : c.op() == ItsLinearConstraint.Op.GT ? Lincons1.SUP
                 : Lincons1.SUPEQ;
        return new Lincons1(kind, e);
    }
}
