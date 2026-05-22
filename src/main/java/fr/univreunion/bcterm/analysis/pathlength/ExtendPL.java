package fr.univreunion.bcterm.analysis.pathlength;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import apron.Abstract1;
import apron.ApronException;
import apron.Environment;
import apron.Lincons1;

/**
 * {@code extend^PL} — lifts a callee's path-length denotation to the caller's frame.
 *
 * <p>Def 44 of Spoto-Mesnard-Payet TOPLAS 2010, pp.39-40.  Given the callee's
 * denotation {@code pl ∈ PL_{p+1,0 → lo,so}} and the call-site context, produces
 * a polyhedron in {@code PL_{lq, p+1+x → lq, x+so}} that describes how the
 * caller's path-length variables change across the call.
 *
 * <p>The four auxiliary constraint sets (paper p.40):
 * <ul>
 *   <li><b>US</b> – {@code s̄^i = s̃^i} for non-arg stack positions {@code i < x}
 *       that cannot share with any possibly-updated parameter;</li>
 *   <li><b>MSA</b> – {@code T^k = s̃^i} when {@code s̃^i} is a definite alias of
 *       callee param {@code k} and that param is not modified;</li>
 *   <li><b>UL</b> – {@code l̄^i = l̃^i} for caller locals that cannot share with
 *       any possibly-updated parameter;</li>
 *   <li><b>MLA</b> – {@code T^k = l̃^i} when {@code l̃^i} is a definite alias of
 *       callee param {@code k} and that param is not modified.</li>
 * </ul>
 *
 * <p>The callee's output locals are renamed to temporary T-variables and
 * existentially quantified away at the end via Fourier-Motzkin projection.
 */
public final class ExtendPL {

    private ExtendPL() {}

    // =========================================================================
    // Full implementation — Def 44
    // =========================================================================

    /**
     * Computes {@code extend^PL} with precise aliasing information.
     *
     * @param lq              caller's local count ({@code l_q})
     * @param x               non-argument stack depth; total caller stack = {@code p+1+x}
     * @param p               number of non-receiver arguments (callee takes {@code p+1} args)
     * @param pl              callee denotation in {@code PL_{p+1, 0 → lo_c, so_c}}
     * @param modifiedParams  indices {@code k} of callee params written by a {@code store k}
     * @param stackShares     caller stack indices {@code i} (0 ≤ i &lt; x) that might share
     *                        with any possibly-updated parameter
     * @param localShares     caller local indices {@code i} (0 ≤ i &lt; lq) that might share
     *                        with any possibly-updated parameter
     * @param stackAliases    map: caller stack index {@code i} → callee param index {@code k}
     *                        (definite alias, used for MSA constraints)
     * @param localAliases    map: caller local index {@code i} → callee param index {@code k}
     *                        (definite alias, used for MLA constraints)
     * @return polyhedron in {@code PL_{lq, p+1+x → lq, x+so_c}}
     */
    public static PLPolyhedron of(int lq, int x, int p, PLPolyhedron pl,
            Set<Integer> modifiedParams,
            Set<Integer> stackShares,
            Set<Integer> localShares,
            Map<Integer, Integer> stackAliases,
            Map<Integer, Integer> localAliases) {

        int lo_c = pl.lo;   // callee output local count
        int so_c = pl.so;   // callee output stack count: 0 = void, 1 = non-void
        int sq = p + 1 + x;

        try (ApronScope sc = ApronScope.open()) {
            // a starts as the caller's (unowned) pl.abs; every renameCopy/changeEnvironmentCopy
            // below allocates a fresh native polyhedron we own and must free. They are registered
            // with the scope (never pl.abs itself) and bulk-disposed at closeKeeping below, except
            // the single result that escapes — so this hot call leaves no transient native behind.
            Abstract1 a = pl.abs;

            // Step 1: rename callee output locals lo_k → "Tl" + k  (T-vars, projected out later)
            if (lo_c > 0) {
                String[] from = new String[lo_c];
                String[] to   = new String[lo_c];
                for (int k = 0; k < lo_c; k++) { from[k] = "lo" + k; to[k] = "Tl" + k; }
                a = ApronScope.track(a.renameCopy(PLPolyhedron.mgr(), from, to));
            }

            // Step 2: rename callee input locals li_k → caller arg stack si_{k+x}
            //   The callee's p+1 params correspond to the top p+1 stack positions of the caller.
            {
                String[] from = new String[p + 1];
                String[] to   = new String[p + 1];
                for (int k = 0; k <= p; k++) { from[k] = "li" + k; to[k] = "si" + (k + x); }
                a = ApronScope.track(a.renameCopy(PLPolyhedron.mgr(), from, to));
            }

            // Step 3: rename callee return stack so_0 → caller output so_{x}
            //   Skip when x == 0: "so0" already maps to the correct position.
            if (so_c == 1 && x > 0) {
                a = ApronScope.track(a.renameCopy(PLPolyhedron.mgr(), new String[]{"so0"}, new String[]{"so" + x}));
            }

            // Build joint environment: {li*, si*, Tl*, lo*, so*}
            List<String> jvars = new ArrayList<>();
            for (int k = 0; k < lq;      k++) jvars.add("li" + k);
            for (int k = 0; k < sq;      k++) jvars.add("si" + k);
            for (int k = 0; k < lo_c;    k++) jvars.add("Tl" + k);
            for (int k = 0; k < lq;      k++) jvars.add("lo" + k);
            for (int k = 0; k < x + so_c; k++) jvars.add("so" + k);
            Environment jenv = new Environment(new String[0], jvars.toArray(new String[0]));

            // Extend transformed pl to joint env (missing dims added unconstrained, project=false)
            Abstract1 aj = ApronScope.track(a.changeEnvironmentCopy(PLPolyhedron.mgr(), jenv, false));

            // Build US ∪ MSA ∪ UL ∪ MLA auxiliary constraints
            List<Lincons1> auxCs = new ArrayList<>();

            // US: s̄^i = s̃^i  for non-arg stack i not sharing with any modified param
            for (int i = 0; i < x; i++) {
                if (!stackShares.contains(i)) {
                    auxCs.add(Unchanged.makeEq(jenv, "so" + i, "si" + i));
                }
            }

            // MSA: T^k = s̃^i  for definite stack alias i→k, param k unmodified.
            // "Unmodified" must mean the callee left local k's PATH LENGTH untouched —
            // not merely that it mutated no caller-reachable heap (modifiedParams).
            // A callee that reassigns the param (e.g. `void m(Node b){ b = b.next; }`,
            // a `store k` with no putfield) leaves modifiedParams = ∅, yet its summary
            // has lo_k = li_k − 1; pinning T^k (= lo_k) to the caller alias s̃^i = li_k
            // then forces li_k = li_k − 1, collapsing the caller relation to ⊥ and
            // unsoundly dropping a real transition (audit U4). Gate MSA/MLA on the
            // summary actually entailing lo_k = li_k, which also subsumes the
            // heap-mutation case (a grown param has lo_k ≠ li_k). MSA-out below still
            // uses modifiedParams: only a HEAP mutation carries the param's new length
            // onto a surviving caller alias; a local reassignment does not.
            for (Map.Entry<Integer, Integer> e : stackAliases.entrySet()) {
                int i = e.getKey();
                int k = e.getValue();
                if (i >= 0 && i < x && k >= 0 && k <= p
                        && !modifiedParams.contains(k) && calleeKeepsLocal(pl, k)) {
                    auxCs.add(Unchanged.makeEq(jenv, "Tl" + k, "si" + i));
                }
            }

            // UL: l̄^i = l̃^i  for caller locals not sharing with any modified param
            for (int i = 0; i < lq; i++) {
                if (!localShares.contains(i)) {
                    auxCs.add(Unchanged.makeEq(jenv, "lo" + i, "li" + i));
                }
            }

            // MLA: T^k = l̃^i  for definite local alias i→k, param k unmodified
            // (same gate as MSA — see above).
            for (Map.Entry<Integer, Integer> e : localAliases.entrySet()) {
                int i = e.getKey();
                int k = e.getValue();
                if (i >= 0 && i < lq && k >= 0 && k <= p
                        && !modifiedParams.contains(k) && calleeKeepsLocal(pl, k)) {
                    auxCs.add(Unchanged.makeEq(jenv, "Tl" + k, "li" + i));
                }
            }

            // Modified-param alias OUTPUT (MSA-out / MLA-out): a caller variable
            // that is a definite alias of a MODIFIED callee param k still points to
            // that object after the call, so its NEW path length equals the param's
            // OUTPUT length T^k (= lo_k of the callee). This is what carries a
            // constructor's heap growth onto the surviving `new` reference of the
            // `new X(…); <init>` idiom (and any in-place mutation of an aliased
            // argument). It complements MSA/MLA, which cover only UNMODIFIED params,
            // and only fires when modified aliases are supplied — existing callers
            // (modifiedParams = ∅ on their aliases) are unaffected.
            for (Map.Entry<Integer, Integer> e : stackAliases.entrySet()) {
                int i = e.getKey();
                int k = e.getValue();
                if (i >= 0 && i < x && k >= 0 && k <= p && modifiedParams.contains(k)) {
                    auxCs.add(Unchanged.makeEq(jenv, "so" + i, "Tl" + k));
                }
            }
            for (Map.Entry<Integer, Integer> e : localAliases.entrySet()) {
                int i = e.getKey();
                int k = e.getValue();
                if (i >= 0 && i < lq && k >= 0 && k <= p && modifiedParams.contains(k)) {
                    auxCs.add(Unchanged.makeEq(jenv, "lo" + i, "Tl" + k));
                }
            }

            // Meet transformed pl with auxiliary constraints
            if (!auxCs.isEmpty()) {
                Abstract1 auxA = ApronScope.track(new Abstract1(PLPolyhedron.mgr(), jenv));
                auxA = ApronScope.track(auxA.meetCopy(PLPolyhedron.mgr(), auxCs.toArray(new Lincons1[0])));
                aj = ApronScope.track(aj.meetCopy(PLPolyhedron.mgr(), auxA));
            }

            // Project away T-vars (∃_T): switch to result env, project=true = existential projection
            Environment renv = PLPolyhedron.buildEnv(lq, sq, lq, x + so_c);
            Abstract1 result = ApronScope.track(aj.changeEnvironmentCopy(PLPolyhedron.mgr(), renv, true));

            PLPolyhedron out = new PLPolyhedron(lq, sq, lq, x + so_c, result);
            sc.closeKeeping(out);
            return out;
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Whether the callee summary {@code pl} <em>entails</em> {@code lo_k = li_k} —
     * i.e. it proves the callee leaves the path length of its {@code k}-th local
     * (a parameter) unchanged. Only then is the MSA/MLA tie {@code T^k = caller-alias}
     * sound (Def 44): if the callee reassigns or grows local {@code k}, the summary
     * relates {@code lo_k} to {@code li_k} strictly and the tie would contradict it.
     * A degenerate (⊥) summary or a missing {@code lo_k}/{@code li_k} returns
     * {@code false} (conservatively suppress the tie).
     */
    private static boolean calleeKeepsLocal(PLPolyhedron pl, int k) {
        if (k < 0 || k >= pl.li || k >= pl.lo) return false;
        try {
            if (pl.abs.isBottom(PLPolyhedron.mgr())) return false;
            Environment env = pl.abs.getEnvironment();
            // Entailment of lo_k = li_k as the conjunction of two inequalities — more
            // robust than satisfy() on a single EQ constraint.
            apron.Linexpr1 ge = new apron.Linexpr1(env, new apron.Linterm1[]{
                    new apron.Linterm1(PLPolyhedron.lo(k), new apron.MpqScalar(1)),
                    new apron.Linterm1(PLPolyhedron.li(k), new apron.MpqScalar(-1))},
                    new apron.MpqScalar(0));                                   // lo_k - li_k >= 0
            apron.Linexpr1 le = new apron.Linexpr1(env, new apron.Linterm1[]{
                    new apron.Linterm1(PLPolyhedron.lo(k), new apron.MpqScalar(-1)),
                    new apron.Linterm1(PLPolyhedron.li(k), new apron.MpqScalar(1))},
                    new apron.MpqScalar(0));                                   // li_k - lo_k >= 0
            return pl.abs.satisfy(PLPolyhedron.mgr(), new Lincons1(Lincons1.SUPEQ, ge))
                && pl.abs.satisfy(PLPolyhedron.mgr(), new Lincons1(Lincons1.SUPEQ, le));
        } catch (ApronException e) {
            return false;
        }
    }

    // =========================================================================
    // Conservative overload — sound but maximally imprecise
    // =========================================================================

    /**
     * Conservative {@code extend^PL}: assumes every caller variable might share
     * with every modified parameter (US = UL = MSA = MLA = ∅).
     *
     * <p>This is the sound over-approximation used when precise sharing/aliasing
     * information is unavailable.  The return value (if non-void) is still
     * constrained by the callee's body; only the caller's locals and non-argument
     * stack are left unconstrained in the output.
     *
     * @param lq  caller's local count
     * @param x   non-argument stack depth ({@code sq = p+1+x})
     * @param p   number of non-receiver arguments
     * @param pl  callee denotation in {@code PL_{p+1, 0 → lo_c, so_c}}
     */
    public static PLPolyhedron of(int lq, int x, int p, PLPolyhedron pl) {
        Set<Integer> allParams = new HashSet<>();
        for (int k = 0; k <= p; k++) allParams.add(k);
        Set<Integer> allStack = new HashSet<>();
        for (int i = 0; i < x; i++) allStack.add(i);
        Set<Integer> allLocals = new HashSet<>();
        for (int i = 0; i < lq; i++) allLocals.add(i);
        return of(lq, x, p, pl, allParams, allStack, allLocals,
                Collections.emptyMap(), Collections.emptyMap());
    }
}
