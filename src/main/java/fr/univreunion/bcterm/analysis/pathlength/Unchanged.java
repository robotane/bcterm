package fr.univreunion.bcterm.analysis.pathlength;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import apron.Abstract1;
import apron.ApronException;
import apron.Environment;
import apron.Lincons1;
import apron.Linexpr1;
import apron.Linterm1;
import apron.MpqScalar;

import fr.univreunion.bcterm.analysis.aliasing.AliasExpression;
import fr.univreunion.bcterm.analysis.aliasing.AliasingState;

/**
 * Unchanged constraint set — for every variable {@code v} not modified by the
 * current instruction, adds {@code v^o = v^i} plus non-negativity and definite-
 * aliasing equalities.
 *
 * <p>Def 36 of Spoto-Mesnard-Payet TOPLAS 2010, p.31:
 * <pre>
 *   unchanged(L, S) ≜
 *     { l_j^o = l_j^i | j ∉ L }
 *   ∧ { s_k^o = s_k^i | k ∉ S, k &lt; min(m_in, m_out) }
 *   ∧ { l_j^i ≥ 0 | all j }
 *   ∧ { s_k^i ≥ 0 | all k }
 *   ∧ { l_j^i = l_k^i | l_j and l_k are definitely aliased }
 * </pre>
 *
 * <p>The aliasing constraints from the last bullet are provided by
 * {@link AliasingState} (Nikolić &amp; Spoto ICTAC 2012); they express that two
 * variables pointing to the same heap cell have equal path lengths.
 */
public final class Unchanged {

    private Unchanged() {}

    /**
     * Memoised construction (-Dbcterm.unchangedMemo). Every denotation rebuilds its
     * unchanged-relation from scratch — a top {@code Abstract1} met with the whole
     * constraint set, the single hottest native leaf of the PL phase — yet the result
     * is a pure function of a small finite key: the four dimension counts, the
     * modified-index sets, the reference masks and the definite-alias pairs, which
     * recur across every inner/outer fixpoint iteration of the same code. The cache
     * keeps one never-escaping master per key and hands out {@link PLPolyhedron#copy}
     * copies, so caller ownership (callers dispose their result) is unchanged; masters
     * are disposed only on LRU eviction. Copies of a deterministic master are the very
     * polyhedron the constraint build would produce, so results are byte-identical —
     * validated on Kitten (stdout byte-id, 98.6% hit rate, PL −33%), scrabbly and
     * tpdb_julia09 (benchmarks/unchanged_memo_gate.sh). On by default; disable with
     * {@code -Dbcterm.unchangedMemo=false}.
     */
    private static final boolean MEMO = Boolean.parseBoolean(System.getProperty("bcterm.unchangedMemo", "true"));
    private static final int MEMO_MAX = Integer.getInteger("bcterm.unchangedMemoMax", 8192);
    private static final boolean MEMO_STATS = Boolean.getBoolean("bcterm.unchangedMemoStats");
    private static final java.util.concurrent.atomic.AtomicLong MEMO_HITS = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong MEMO_MISSES = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.LinkedHashMap<String, PLPolyhedron> CACHE =
            new java.util.LinkedHashMap<String, PLPolyhedron>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, PLPolyhedron> e) {
                    if (size() <= MEMO_MAX) return false;
                    e.getValue().dispose();   // master: never escaped, safe to free
                    return true;
                }
            };
    static {
        if (MEMO_STATS) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> System.err.printf(
                    "[unchangedMemo] hits=%d misses=%d (%.1f%% hit)%n",
                    MEMO_HITS.get(), MEMO_MISSES.get(),
                    100.0 * MEMO_HITS.get() / Math.max(1, MEMO_HITS.get() + MEMO_MISSES.get())),
                    "unchangedMemo-report"));
        }
    }

    /**
     * Convenience overload without type information.
     *
     * <p>When the reference/integer type of each variable is unknown, no
     * non-negativity constraint is emitted: per Def 24 an integer variable's
     * path length is its (possibly negative) value, so forcing {@code v ≥ 0}
     * on a variable that might be an integer is <em>unsound</em>.  Omitting
     * {@code ≥ 0} on a reference is merely imprecise.  Hence "unknown" defaults
     * to the sound side (no {@code ≥ 0}).
     */
    public static PLPolyhedron of(int n, int mIn, int mOut,
                                   Set<Integer> modLocals, Set<Integer> modStack,
                                   AliasingState aliases) {
        return of(n, mIn, mOut, modLocals, modStack, null, null, aliases);
    }

    /**
     * Generates the {@code unchanged(L, S)} polyhedron (Def 36, faithful).
     *
     * @param n          number of local variables (same in input and output)
     * @param mIn        input stack size
     * @param mOut       output stack size
     * @param modLocals  set complement of L — indices of modified output locals
     *                   (excluded from the {@code lo_j = li_j} identity)
     * @param modStack   set complement of S — indices of modified output stack
     *                   positions (excluded from the {@code so_k = si_k} identity)
     * @param localRef   {@code localRef[j]} true iff local j has reference (non-integer)
     *                   type at this point; {@code null} = unknown (no {@code ≥0})
     * @param stackRef   {@code stackRef[k]} true iff input stack k has reference type;
     *                   {@code null} = unknown (no {@code ≥0})
     * @param aliases    current aliasing state; {@code null} means no alias constraints
     */
    public static PLPolyhedron of(int n, int mIn, int mOut,
                                   Set<Integer> modLocals, Set<Integer> modStack,
                                   boolean[] localRef, boolean[] stackRef,
                                   AliasingState aliases) {
        try {
            // Definite-aliasing pairs (Def 36, all four groups): l^i = l^j, s^i = s^j,
            // s^i = l^j on INPUT variables. Collected up front (pure Java) so they can
            // key the memo; AliasingState indexes locals 0..n-1 first, then stack.
            List<String> aliasPairs = new ArrayList<String>();
            if (aliases != null) {
                int size = aliases.size();
                for (int i = 0; i < size; i++) {
                    String vi = inputVarForIndex(i, n);
                    if (vi == null) continue;
                    for (AliasExpression ae : aliases.getAliases(i)) {
                        if (!(ae instanceof AliasExpression.Var)) continue;
                        int j = aliasIndex(((AliasExpression.Var) ae).getName(), n, mIn);
                        if (j < 0 || j >= i) continue;   // add each pair once (j < i)
                        String vj = inputVarForIndex(j, n);
                        if (vj != null) { aliasPairs.add(vi); aliasPairs.add(vj); }
                    }
                }
            }

            String key = null;
            if (MEMO) {
                StringBuilder kb = new StringBuilder(64);
                kb.append(n).append(',').append(mIn).append(',').append(mOut).append('|');
                for (int j = 0; j < n; j++) kb.append(modLocals.contains(j) ? '1' : '0');
                kb.append('|');
                int minS = Math.min(mIn, mOut);
                for (int k = 0; k < minS; k++) kb.append(modStack.contains(k) ? '1' : '0');
                kb.append('|');
                for (int j = 0; j < n; j++)
                    kb.append(localRef != null && j < localRef.length && localRef[j] ? '1' : '0');
                kb.append('|');
                for (int k = 0; k < mIn; k++)
                    kb.append(stackRef != null && k < stackRef.length && stackRef[k] ? '1' : '0');
                kb.append('|');
                for (String v : aliasPairs) kb.append(v).append(';');
                key = kb.toString();
                synchronized (CACHE) {
                    PLPolyhedron master = CACHE.get(key);
                    if (master != null) {
                        if (MEMO_STATS) MEMO_HITS.incrementAndGet();
                        return master.copy();   // copy inside the lock: eviction can't free master mid-copy
                    }
                }
                if (MEMO_STATS) MEMO_MISSES.incrementAndGet();
            }

            Environment env = PLPolyhedron.buildEnv(n, mIn, n, mOut);
            List<Lincons1> cs = new ArrayList<Lincons1>();

            // Identity constraints for unchanged locals: lo_j = li_j
            for (int j = 0; j < n; j++) {
                if (!modLocals.contains(j)) {
                    cs.add(makeEq(env, PLPolyhedron.lo(j), PLPolyhedron.li(j)));
                }
            }

            // Identity constraints for unchanged stack positions: so_k = si_k
            // Only for k present in both input and output and not in modStack
            int minStack = Math.min(mIn, mOut);
            for (int k = 0; k < minStack; k++) {
                if (!modStack.contains(k)) {
                    cs.add(makeEq(env, PLPolyhedron.so(k), PLPolyhedron.si(k)));
                }
            }

            // Non-negativity — Def 36: only for variables of NON-integer type.
            for (int j = 0; j < n; j++) {
                if (localRef != null && j < localRef.length && localRef[j]) {
                    cs.add(makeNonneg(env, PLPolyhedron.li(j)));
                }
            }
            for (int k = 0; k < mIn; k++) {
                if (stackRef != null && k < stackRef.length && stackRef[k]) {
                    cs.add(makeNonneg(env, PLPolyhedron.si(k)));
                }
            }

            for (int p = 0; p < aliasPairs.size(); p += 2) {
                cs.add(makeEq(env, aliasPairs.get(p), aliasPairs.get(p + 1)));
            }

            try (ApronScope sc = ApronScope.open()) {
                // The bare top `new Abstract1(env)` is superseded by meetCopy and orphaned;
                // Unchanged.of runs in every per-instruction denotation (millions of times in
                // the summary fixpoint), so free that transient now rather than leaking one
                // native polyhedron per denotation. The kept result is a fresh meetCopy.
                Abstract1 base = ApronScope.track(new Abstract1(PLPolyhedron.mgr(), env));
                Abstract1 abs = ApronScope.track(base.meetCopy(PLPolyhedron.mgr(), cs.toArray(new Lincons1[0])));
                PLPolyhedron out = new PLPolyhedron(n, mIn, n, mOut, abs);
                sc.closeKeeping(out);
                if (key != null) {
                    synchronized (CACHE) {
                        PLPolyhedron master = CACHE.get(key);
                        if (master != null) {
                            // Raced with another builder of the same key: keep the cached
                            // master (never escaped), hand out a copy, drop our build.
                            out.dispose();
                            return master.copy();
                        }
                        CACHE.put(key, out);
                        return out.copy();   // master stays cached and never escapes
                    }
                }
                return out;
            }
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Constraint builders
    // =========================================================================

    /** {@code var1 - var2 = 0}, i.e., var1 = var2. */
    static Lincons1 makeEq(Environment env, String var1, String var2) throws ApronException {
        Linexpr1 expr = new Linexpr1(env,
                new Linterm1[]{new Linterm1(var1, new MpqScalar(1)),
                               new Linterm1(var2, new MpqScalar(-1))},
                new MpqScalar(0));
        return new Lincons1(Lincons1.EQ, expr);
    }

    /** {@code var ≥ 0}. */
    static Lincons1 makeNonneg(Environment env, String var) throws ApronException {
        Linexpr1 expr = new Linexpr1(env,
                new Linterm1[]{new Linterm1(var, new MpqScalar(1))},
                new MpqScalar(0));
        return new Lincons1(Lincons1.SUPEQ, expr);
    }

    /** {@code coeff1*var1 + coeff2*var2 + cst ≥ 0}. */
    static Lincons1 makeLinear(Environment env,
                                String var1, int coeff1,
                                String var2, int coeff2,
                                int cst) throws ApronException {
        Linexpr1 expr = new Linexpr1(env,
                new Linterm1[]{new Linterm1(var1, new MpqScalar(coeff1)),
                               new Linterm1(var2, new MpqScalar(coeff2))},
                new MpqScalar(cst));
        return new Lincons1(Lincons1.SUPEQ, expr);
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    /**
     * Maps an {@link AliasingState} index (locals 0..n-1, then stack) to the
     * corresponding INPUT path-length variable name ({@code li_k} / {@code si_k}).
     */
    private static String inputVarForIndex(int index, int n) {
        if (index < 0) return null;
        return index < n ? PLPolyhedron.li(index) : PLPolyhedron.si(index - n);
    }

    /**
     * Maps an alias {@code Var} name ({@code "l"+k} or {@code "s"+k}) to its
     * flat {@link AliasingState} index (locals first, then stack). Returns -1
     * when the name is not a local/stack variable in range.
     */
    private static int aliasIndex(String name, int n, int mIn) {
        if (name == null || name.length() < 2) return -1;
        char c = name.charAt(0);
        try {
            int k = Integer.parseInt(name.substring(1));
            if (c == 'l') return (k >= 0 && k < n) ? k : -1;
            if (c == 's') return (k >= 0 && k < mIn) ? n + k : -1;
        } catch (NumberFormatException ignored) {}
        return -1;
    }
}
