package fr.univreunion.bcterm.solver;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.its.ItsLinearConstraint;
import fr.univreunion.bcterm.its.ItsLinearExpression;
import fr.univreunion.bcterm.its.ItsTransition;

/**
 * In-process, PTIME, <em>no-Apron</em> size-change termination test (Lee, Jones &amp;
 * Ben-Amram, POPL 2001) over BCTerm's in-memory path-length ITS — tier-1 of the
 * "pure Julia" cascade.
 *
 * <p>This is the BCTerm-side twin of {@code fr.univreunion.rati.ranking.SizeChangeTermination}
 * (which operates on RaTI's mirror ITS classes). Running it here, on the
 * {@link IntegerTransitionSystem} BCTerm already holds before it prints a KoAT file,
 * lets {@code Main} discharge an SCT-provable method <em>without spawning the RaTI
 * JVM + loading Apron at all</em> — the per-method spawn being the dominant cost at
 * Kitten scale. Because it is pure Java with no native calls, it also sidesteps the
 * libgmp-on-thread-abandon hazard that blocks an in-process Apron prover.
 *
 * <h2>Cascade semantics</h2>
 * {@link #proves} is true for a system <em>iff every non-trivial reachable SCC is
 * SCT-terminating</em>. Otherwise the caller must fall through to the heavyweight
 * Farkas/Apron tier (RaTI). SCT never reports a non-terminating system as terminating.
 *
 * <h2>Soundness</h2>
 * An arc {@code x_i ⇒ y_j} is emitted ONLY when the transition relation provably
 * entails the (non-)strict decrease — read off genuine two-variable difference
 * constraints closed by Floyd-Warshall. Missing an arc can only make us FAIL to prove
 * termination, never wrongly prove it. Conservative = sound.
 */
public final class SizeChangeTermination {

    /** Arc strengths, ordered: none &lt; non-strict (↓=) &lt; strict (↓). */
    private static final byte NONE = 0, GTE = 1, GT = 2;

    private static final long INF = Long.MAX_VALUE / 4;
    private static final int MAX_CLOSURE = Integer.getInteger("bcterm.sctMaxClosure", 200_000);
    // Wall-clock cap (ms) on the closure. DEFAULT 0 (disabled): the closure is already bounded
    // STRUCTURALLY by MAX_CLOSURE (graph count) and SCT_MAX_ARCS (pre-check), so termination is
    // deterministic without a timer. A positive value reinstates an early wall-clock punt.
    private static final long CLOSURE_MS = Long.getLong("bcterm.sctClosureMs", 0);

    /**
     * §8 structural cap on the SCT fallback: the maximum intra-SCC arc count (base
     * size-change graphs) whose closure is attempted. The closure is PSPACE in the arc
     * count, so a dense SCC grinds to the {@link #CLOSURE_MS} timer and punts anyway —
     * but non-deterministically and after paying the grind. Above this cap the SCC is
     * declared unproved outright (a deterministic punt, never a non-termination claim),
     * exactly the ranking's {@code SCC_MAX_TRANSITIONS} §8 "worst-case assumption when
     * complexity explodes" applied to size-change closure. Sound: SCT is a fallback that
     * only ever turns UNKNOWN into TERMINATES, so capping it only forgoes a proof. The
     * fallback's precision edge over the polyhedral engine is confined to small SCCs
     * (measured: on Kitten every SCT recovery is a 4-arc SCC; the ≥29-arc closures cost
     * ~77s to recover nothing). {@code -Dbcterm.sctMaxArcs=N} overrides; {@code 0} disables.
     */
    private static final int SCT_MAX_ARCS = Integer.getInteger("bcterm.sctMaxArcs", 24);

    private SizeChangeTermination() {}

    /**
     * True iff every non-trivial SCC reachable from {@code entry} has an SCT
     * termination proof within budget. A NO (some SCC not proved, or budget
     * exhausted) means the caller must keep the heavyweight tier; it is never a
     * claim of non-termination.
     */
    public static boolean proves(IntegerTransitionSystem its, String entry) {
        if (its == null || entry == null) return false;
        Set<String> reachable = reachableFrom(its, entry);
        // Filtered per reachable source from the shared index instead of a full
        // transition scan; each source's list keeps the transition order, so the
        // SCC and SCG enumerations below are unchanged.
        Map<String, List<ItsTransition>> index = its.sourceIndex();
        Map<String, List<ItsTransition>> bySource = new HashMap<String, List<ItsTransition>>();
        for (String s : reachable) {
            for (ItsTransition t : index.getOrDefault(s, Collections.<ItsTransition>emptyList())) {
                if (!t.isSupported() || !reachable.contains(t.target().name())) continue;
                bySource.computeIfAbsent(s, k -> new ArrayList<ItsTransition>()).add(t);
            }
        }

        List<Set<String>> nonTrivial = new ArrayList<Set<String>>();
        for (Set<String> c : sccs(reachable, bySource)) if (isCyclic(c, bySource)) nonTrivial.add(c);
        // Cheapest SCCs first: front-load the easy verdicts before any dense closure.
        nonTrivial.sort((a, b) -> Integer.compare(a.size(), b.size()));

        for (Set<String> scc : nonTrivial) {
            List<Scg> base = new ArrayList<Scg>();
            for (String s : scc)
                for (ItsTransition t : bySource.getOrDefault(s, Collections.emptyList()))
                    if (scc.contains(t.target().name())) base.add(build(t));
            // §8 structural cap (see SCT_MAX_ARCS): a dense SCC's closure is a doomed grind
            // to the timer — punt it deterministically before paying the closure.
            if (SCT_MAX_ARCS > 0 && base.size() > SCT_MAX_ARCS) return false;
            if (!decideMemo(base)) return false;   // not-SCT or budget-hit ⇒ punt
        }
        return true;   // every non-trivial SCC proved (vacuously true if acyclic)
    }

    /**
     * Content-keyed memo of {@link #decide} (-Dbcterm.sctMemo). {@code proves} is
     * called once per method entry on the whole-program ITS, so a shared SCC (a
     * library loop reachable from many entries) pays its PSPACE closure once per
     * entry that reaches it. The decision is a pure function of the base
     * size-change graphs; the key is their exact sequence (src, tgt, matrix in
     * base order — identical for a given SCC since both the SCC's node strings
     * and the transition order are entry-independent), so equal keys replay the
     * identical closure, budget punt included: verdicts are byte-identical.
     * Distinct SCCs are bounded by the program, so the map stays small.
     *
     * <p>Default ON (kill-switch {@code -Dbcterm.sctMemo=false}): byte-identical
     * verdicts on Kitten (stdout) and scrabbly+tpdb_julia09; Kitten proof phase
     * −3-5 s (41-49 s → 37.5-38.0 s interleaved).
     */
    private static final boolean DECIDE_MEMO =
            Boolean.parseBoolean(System.getProperty("bcterm.sctMemo", "true"));
    private static final java.util.concurrent.ConcurrentHashMap<String, Boolean> DECIDE_CACHE =
            DECIDE_MEMO ? new java.util.concurrent.ConcurrentHashMap<String, Boolean>() : null;

    private static boolean decideMemo(List<Scg> base) {
        if (!DECIDE_MEMO) return decide(base);
        StringBuilder sb = new StringBuilder(base.size() * 48);
        for (Scg g : base) {
            sb.append(g.src).append('>').append(g.tgt).append(':');
            for (byte[] row : g.m) {
                for (byte v : row) sb.append((char) ('0' + v));
                sb.append('|');
            }
            sb.append(';');
        }
        String key = sb.toString();
        Boolean hit = DECIDE_CACHE.get(key);
        if (hit != null) return hit.booleanValue();
        boolean v = decide(base);
        DECIDE_CACHE.put(key, Boolean.valueOf(v));
        return v;
    }

    // ------------------------------------------------------------- SCG model

    /**
     * A size-change graph for a call {@code src(x⃗) -> tgt(y⃗)}: arcs x_i ⇒ y_j.
     *
     * <p>Identity is the content (src, tgt, matrix): the closure dedups graphs by this.
     * Hash/equals are computed directly over the byte matrix — no per-graph {@code String}
     * key — which was the dominant closure cost (the {@code StringBuilder.append} hot spot).
     * The dedup SET is byte-identical to the old string-keyed map, so verdicts are unchanged.
     */
    private static final class Scg {
        final String src, tgt;
        final byte[][] m;
        final int ni, nj;
        final int hash;
        Scg(String src, String tgt, byte[][] m) {
            this.src = src; this.tgt = tgt; this.m = m;
            this.ni = m.length; this.nj = ni == 0 ? 0 : m[0].length;
            int h = src.hashCode();
            h = 31 * h + tgt.hashCode();
            for (byte[] row : m) for (byte v : row) h = 31 * h + v;
            this.hash = h;
        }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Scg)) return false;
            Scg b = (Scg) o;
            return hash == b.hash && ni == b.ni && nj == b.nj
                    && src.equals(b.src) && tgt.equals(b.tgt) && sameMatrix(this, b);
        }
    }

    /** Compose {@code a:p→q} with {@code b:q→r} into {@code p→r} (boolean-matrix, 3-valued). */
    private static Scg compose(Scg a, Scg b) {
        byte[][] r = new byte[a.ni][b.nj];
        for (int i = 0; i < a.ni; i++) {
            byte[] ai = a.m[i];
            for (int k = 0; k < a.nj; k++) {
                byte aik = ai[k];
                if (aik == NONE) continue;
                byte[] bk = b.m[k];
                for (int j = 0; j < b.nj; j++) {
                    byte bkj = bk[j];
                    if (bkj == NONE) continue;
                    byte s = (aik == GT || bkj == GT) ? GT : GTE;
                    if (s > r[i][j]) r[i][j] = s;
                }
            }
        }
        return new Scg(a.src, b.tgt, r);
    }

    private static boolean sameMatrix(Scg a, Scg b) {
        if (a.ni != b.ni || a.nj != b.nj) return false;
        for (int i = 0; i < a.ni; i++)
            for (int j = 0; j < a.nj; j++)
                if (a.m[i][j] != b.m[i][j]) return false;
        return true;
    }

    // --------------------------------------------------------- SCT decision

    /**
     * Transitive closure of {@code base} under composition, then the SCT test:
     * terminating iff every idempotent self-graph {@code G:p→p} (G∘G = G) has an
     * in-situ strict thread {@code G[i][i] = ↓}. Returns false on a budget hit
     * (sound punt).
     */
    private static boolean decide(List<Scg> base) {
        Set<Scg> all = new HashSet<Scg>();
        Map<String, List<Scg>> bySrc = new HashMap<String, List<Scg>>();
        Map<String, List<Scg>> byTgt = new HashMap<String, List<Scg>>();
        Deque<Scg> work = new ArrayDeque<Scg>();
        for (Scg g : base) if (all.add(g)) { index(g, bySrc, byTgt); work.add(g); }

        long start = System.currentTimeMillis();
        while (!work.isEmpty()) {
            if (all.size() > MAX_CLOSURE || (CLOSURE_MS > 0 && System.currentTimeMillis() - start > CLOSURE_MS))
                return false;   // budget hit ⇒ punt (sound)
            Scg g = work.poll();
            List<Scg> pre = byTgt.get(g.src);
            List<Scg> post = bySrc.get(g.tgt);
            Scg[] preA = pre == null ? new Scg[0] : pre.toArray(new Scg[0]);
            Scg[] postA = post == null ? new Scg[0] : post.toArray(new Scg[0]);
            for (Scg h : preA) add(compose(h, g), all, bySrc, byTgt, work);
            for (Scg h : postA) add(compose(g, h), all, bySrc, byTgt, work);
        }

        for (Scg g : all) {
            if (!g.src.equals(g.tgt)) continue;
            if (!sameMatrix(g, compose(g, g))) continue;   // idempotent only
            boolean strictThread = false;
            int n = Math.min(g.ni, g.nj);
            for (int i = 0; i < n; i++) if (g.m[i][i] == GT) { strictThread = true; break; }
            if (!strictThread) return false;
        }
        return true;
    }

    private static void add(Scg g, Set<Scg> all, Map<String, List<Scg>> bySrc,
            Map<String, List<Scg>> byTgt, Deque<Scg> work) {
        if (all.add(g)) { index(g, bySrc, byTgt); work.add(g); }
    }

    private static void index(Scg g, Map<String, List<Scg>> bySrc, Map<String, List<Scg>> byTgt) {
        bySrc.computeIfAbsent(g.src, k -> new ArrayList<Scg>()).add(g);
        byTgt.computeIfAbsent(g.tgt, k -> new ArrayList<Scg>()).add(g);
    }

    // ----------------------------------------------------- arc extraction (DBM)

    /**
     * Builds the size-change graph of a transition by a cheap syntactic DBM:
     * collect genuine two-variable (and one-variable-vs-0) difference facts from the
     * guard, Floyd-Warshall close them, then read off arcs {@code x_i ⇒ y_j} from the
     * bound on {@code (binding of y_j) − x_i}. Conservative = sound.
     */
    private static Scg build(ItsTransition t) {
        List<String> sf = t.source().variables();
        List<String> tf = t.target().variables();
        List<ItsLinearExpression> upd = t.updates();

        LinkedHashMap<String, Integer> idx = new LinkedHashMap<String, Integer>();
        idx.put("#0", 0);
        for (String v : sf) idx.putIfAbsent(v, idx.size());
        for (ItsLinearConstraint c : t.constraints()) for (String v : c.lhs().variables()) idx.putIfAbsent(v, idx.size());
        for (ItsLinearExpression e : upd) for (String v : e.variables()) idx.putIfAbsent(v, idx.size());
        int n = idx.size();
        long[][] d = new long[n][n];
        for (long[] row : d) java.util.Arrays.fill(row, INF);
        for (int i = 0; i < n; i++) d[i][i] = 0;

        for (ItsLinearConstraint c : t.constraints()) addConstraint(c, idx, d);
        for (int k = 0; k < n; k++)
            for (int i = 0; i < n; i++) {
                if (d[i][k] >= INF) continue;
                for (int j = 0; j < n; j++)
                    if (d[k][j] < INF && d[i][k] + d[k][j] < d[i][j]) d[i][j] = d[i][k] + d[k][j];
            }

        byte[][] m = new byte[sf.size()][tf.size()];
        for (int j = 0; j < tf.size(); j++) {
            ItsLinearExpression e = upd.get(j);
            String w; long cst;
            if (e.variables().size() == 1) {
                w = e.variables().iterator().next();
                if (e.coefficient(w) != 1) continue;
                cst = e.constant();
            } else if (e.variables().isEmpty()) {
                w = "#0"; cst = e.constant();
            } else continue;
            Integer wi = idx.get(w);
            if (wi == null) continue;
            for (int i = 0; i < sf.size(); i++) {
                Integer xi = idx.get(sf.get(i));
                if (xi == null) continue;
                long bound = d[wi][xi];
                if (bound >= INF) continue;
                long yb = bound + cst;
                if (yb <= -1) m[i][j] = GT;
                else if (yb <= 0) m[i][j] = GTE;
            }
        }
        return new Scg(t.source().name(), t.target().name(), m);
    }

    private static void addConstraint(ItsLinearConstraint c, Map<String, Integer> idx, long[][] d) {
        Map<String, Long> terms = c.lhs().coefficients();
        long k0 = c.lhs().constant();
        switch (c.op()) {
            case EQ:
                ge(terms, k0, idx, d);
                ge(negate(terms), -k0, idx, d);
                break;
            case GE: ge(terms, k0, idx, d); break;
            case GT: ge(terms, k0 - 1, idx, d); break;   // lhs > 0 ⇒ lhs − 1 ≥ 0 over ℤ
            default: break;
        }
    }

    private static void ge(Map<String, Long> terms, long k0, Map<String, Integer> idx, long[][] d) {
        int z = idx.get("#0");
        if (terms.size() == 1) {
            Map.Entry<String, Long> e = terms.entrySet().iterator().next();
            long co = e.getValue(); Integer a = idx.get(e.getKey());
            if (a == null) return;
            if (co == 1) rel(z, a, k0, d);
            else if (co == -1) rel(a, z, k0, d);
        } else if (terms.size() == 2) {
            java.util.Iterator<Map.Entry<String, Long>> it = terms.entrySet().iterator();
            Map.Entry<String, Long> e1 = it.next(), e2 = it.next();
            long c1 = e1.getValue(), c2 = e2.getValue();
            Integer a = idx.get(e1.getKey()), b = idx.get(e2.getKey());
            if (a == null || b == null) return;
            if (c1 == 1 && c2 == -1) rel(b, a, k0, d);
            else if (c1 == -1 && c2 == 1) rel(a, b, k0, d);
        }
    }

    private static Map<String, Long> negate(Map<String, Long> t) {
        Map<String, Long> r = new LinkedHashMap<String, Long>();
        for (Map.Entry<String, Long> e : t.entrySet()) r.put(e.getKey(), -e.getValue());
        return r;
    }

    private static void rel(int a, int b, long bound, long[][] d) {
        if (bound < d[a][b]) d[a][b] = bound;
    }

    // --------------------------------------------------------- graph utilities

    private static Set<String> reachableFrom(IntegerTransitionSystem its, String entry) {
        Map<String, List<ItsTransition>> adj = its.sourceIndex();
        Set<String> seen = new HashSet<String>();
        Deque<String> dq = new ArrayDeque<String>();
        if (entry != null) { dq.add(entry); seen.add(entry); }
        while (!dq.isEmpty())
            for (ItsTransition t : adj.getOrDefault(dq.poll(), Collections.<ItsTransition>emptyList()))
                if (seen.add(t.target().name())) dq.add(t.target().name());
        return seen;
    }

    private static boolean isCyclic(Set<String> scc, Map<String, List<ItsTransition>> bySource) {
        if (scc.size() > 1) return true;
        String only = scc.iterator().next();
        for (ItsTransition t : bySource.getOrDefault(only, Collections.emptyList()))
            if (t.target().name().equals(only)) return true;
        return false;
    }

    private static List<Set<String>> sccs(Set<String> nodes, Map<String, List<ItsTransition>> bySource) {
        Map<String, Integer> index = new HashMap<String, Integer>();
        Map<String, Integer> low = new HashMap<String, Integer>();
        Set<String> onStack = new HashSet<String>();
        Deque<String> stack = new ArrayDeque<String>();
        List<Set<String>> out = new ArrayList<Set<String>>();
        int[] counter = {0};
        for (String nd : nodes)
            if (!index.containsKey(nd))
                strongConnect(nd, nodes, bySource, index, low, onStack, stack, out, counter);
        return out;
    }

    private static void strongConnect(String v, Set<String> nodes,
            Map<String, List<ItsTransition>> bySource, Map<String, Integer> index,
            Map<String, Integer> low, Set<String> onStack, Deque<String> stack,
            List<Set<String>> out, int[] counter) {
        Deque<String> dfs = new ArrayDeque<String>();
        Deque<Integer> it = new ArrayDeque<Integer>();
        dfs.push(v); it.push(0);
        Map<String, List<String>> succ = new HashMap<String, List<String>>();
        while (!dfs.isEmpty()) {
            String u = dfs.peek();
            if (!index.containsKey(u)) {
                index.put(u, counter[0]); low.put(u, counter[0]); counter[0]++;
                stack.push(u); onStack.add(u);
                List<String> ss = new ArrayList<String>();
                for (ItsTransition t : bySource.getOrDefault(u, Collections.emptyList()))
                    if (nodes.contains(t.target().name())) ss.add(t.target().name());
                succ.put(u, ss);
            }
            List<String> ss = succ.get(u);
            int i = it.pop();
            if (i < ss.size()) {
                it.push(i + 1);
                String w = ss.get(i);
                if (!index.containsKey(w)) { dfs.push(w); it.push(0); }
                else if (onStack.contains(w)) low.put(u, Math.min(low.get(u), index.get(w)));
            } else {
                if (low.get(u).equals(index.get(u))) {
                    Set<String> comp = new LinkedHashSet<String>();
                    String w;
                    do { w = stack.pop(); onStack.remove(w); comp.add(w); } while (!w.equals(u));
                    out.add(comp);
                }
                dfs.pop();
                if (!dfs.isEmpty()) { String p = dfs.peek(); low.put(p, Math.min(low.get(p), low.get(u))); }
            }
        }
    }
}
