package fr.univreunion.bcterm.analysis.pathlength;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import apron.ApronException;
import apron.Environment;
import apron.Lincons1;

import fr.univreunion.bcterm.analysis.aliasing.AliasingState;

/**
 * Per-instruction abstract denotations for path-length analysis.
 *
 * <p>Def 37 of Spoto-Mesnard-Payet TOPLAS 2010, p.31: one
 * {@link PLPolyhedron}-valued transfer function per bytecode in the subset of
 * Def 1.  Each method returns the polyhedron that relates the input
 * path-length variables {@code (li_0,…,li_{n-1}, si_0,…,si_{mIn-1})} to the
 * output variables {@code (lo_0,…,lo_{n-1}, so_0,…,so_{mOut-1})}.
 *
 * <p>All methods build the denotation as:
 * <ol>
 *   <li>Start from the top polyhedron over the full variable set.</li>
 *   <li>Add the instruction-specific constraints.</li>
 *   <li>Meet with {@link Unchanged#of} (identity / non-negativity / alias).</li>
 * </ol>
 *
 * <p>Variable-naming convention (see {@link PLPolyhedron}): {@code "li"+k}
 * for input local k, {@code "si"+k} for input stack k, {@code "lo"+k} for
 * output local k, {@code "so"+k} for output stack k.
 */
public final class PathLengthDenotation {

    private PathLengthDenotation() {}

    // =========================================================================
    // Instruction denotations — Def 37
    // =========================================================================

    /**
     * {@code const n}: push integer constant — path length of integer is 0.
     * Input (n, m) → Output (n, m+1). New top: {@code so_m = 0}.
     */
    public static PLPolyhedron denotConst(int n, int m, AliasingState aliases) {
        // so_m = 0  (integer literal has zero pointer depth)
        // unchanged({}, {m})
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m + 1);
            Set<Integer> S = Collections.singleton(m);
            PLPolyhedron unch = Unchanged.of(n, m, m + 1, Collections.<Integer>emptySet(), S, aliases);
            // so_m = 0: so_m >= 0 AND so_m <= 0
            Lincons1 soMZeroGe = makeZero(env, PLPolyhedron.so(m), true);
            Lincons1 soMZeroLe = makeZero(env, PLPolyhedron.so(m), false);
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m + 1, new Lincons1[]{soMZeroGe, soMZeroLe});
            return unch.meet(instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code dup}: push copy of top of stack.
     * Input (n, m) → Output (n, m+1). New top: {@code so_m = si_{m-1}}.
     */
    public static PLPolyhedron denotDup(int n, int m, AliasingState aliases) {
        // so_m = si_{m-1}
        // unchanged({}, {m})
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m + 1);
            Set<Integer> S = Collections.singleton(m);
            PLPolyhedron unch = Unchanged.of(n, m, m + 1, Collections.<Integer>emptySet(), S, aliases);
            Lincons1 copyTop = Unchanged.makeEq(env, PLPolyhedron.so(m), PLPolyhedron.si(m - 1));
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m + 1, new Lincons1[]{copyTop});
            return unch.meet(instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code new κ}: allocate fresh object — path length is 0 (fields are null).
     * Input (n, m) → Output (n, m+1). New top: {@code so_m = 0}.
     */
    public static PLPolyhedron denotNew(int n, int m, AliasingState aliases) {
        // so_m = 0  (fresh object has no reachable non-null fields)
        // unchanged({}, {m})
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m + 1);
            Set<Integer> S = Collections.singleton(m);
            PLPolyhedron unch = Unchanged.of(n, m, m + 1, Collections.<Integer>emptySet(), S, aliases);
            Lincons1 soMGe = makeZero(env, PLPolyhedron.so(m), true);
            Lincons1 soMLe = makeZero(env, PLPolyhedron.so(m), false);
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m + 1, new Lincons1[]{soMGe, soMLe});
            return unch.meet(instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code load i}: push local {@code i} onto stack.
     * Input (n, m) → Output (n, m+1). New top: {@code so_m = li_i}.
     */
    public static PLPolyhedron denotLoad(int n, int m, int i, AliasingState aliases) {
        // so_m = li_i
        // unchanged({}, {m})
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m + 1);
            Set<Integer> S = Collections.singleton(m);
            PLPolyhedron unch = Unchanged.of(n, m, m + 1, Collections.<Integer>emptySet(), S, aliases);
            Lincons1 copyLocal = Unchanged.makeEq(env, PLPolyhedron.so(m), PLPolyhedron.li(i));
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m + 1, new Lincons1[]{copyLocal});
            return unch.meet(instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code store i}: pop top of stack into local {@code i}.
     * Input (n, m) → Output (n, m-1). Modified local: {@code lo_i = si_{m-1}}.
     */
    public static PLPolyhedron denotStore(int n, int m, int i, AliasingState aliases) {
        // lo_i = si_{m-1}
        // unchanged({i}, {})
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m - 1);
            Set<Integer> L = Collections.singleton(i);
            PLPolyhedron unch = Unchanged.of(n, m, m - 1, L, Collections.<Integer>emptySet(), aliases);
            Lincons1 storeVal = Unchanged.makeEq(env, PLPolyhedron.lo(i), PLPolyhedron.si(m - 1));
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m - 1, new Lincons1[]{storeVal});
            return unch.meet(instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code add}: pop two integers, push their sum.
     * Input (n, m) → Output (n, m-1). {@code so_{m-2} = si_{m-2} + si_{m-1}}.
     */
    public static PLPolyhedron denotAdd(int n, int m, AliasingState aliases) {
        // so_{m-2} = si_{m-2} + si_{m-1}
        // (exact: integer addition is deterministic)
        // unchanged({}, {m-2})  — note m-2 is excluded since instruction writes it
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m - 1);
            Set<Integer> S = Collections.singleton(m - 2);
            PLPolyhedron unch = Unchanged.of(n, m, m - 1, Collections.<Integer>emptySet(), S, aliases);
            // so_{m-2} = si_{m-2} + si_{m-1}:
            //   so_{m-2} - si_{m-2} - si_{m-1} = 0
            apron.Linexpr1 sumExpr = new apron.Linexpr1(env,
                    new apron.Linterm1[]{
                            new apron.Linterm1(PLPolyhedron.so(m-2), new apron.MpqScalar(1)),
                            new apron.Linterm1(PLPolyhedron.si(m-2), new apron.MpqScalar(-1)),
                            new apron.Linterm1(PLPolyhedron.si(m-1), new apron.MpqScalar(-1))},
                    new apron.MpqScalar(0));
            Lincons1 addEq = new Lincons1(Lincons1.EQ, sumExpr);
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m - 1, new Lincons1[]{addEq});
            return unch.meet(instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code getfield f}: pop reference, push field value.
     * Input (n, m) → Output (n, m). {@code so_{m-1} ≤ si_{m-1} - 1}.
     *
     * <p>The field value has a strictly shorter path than the containing object
     * (Def 37): {@code so_{m-1} ≤ si_{m-1} − 1}, i.e., one step closer to a
     * leaf in the heap graph.
     */
    public static PLPolyhedron denotGetfield(int n, int m, AliasingState aliases) {
        // so_{m-1} <= si_{m-1} - 1
        // i.e., si_{m-1} - so_{m-1} - 1 >= 0
        // unchanged({}, {m-1})
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m);
            Set<Integer> S = Collections.singleton(m - 1);
            PLPolyhedron unch = Unchanged.of(n, m, m, Collections.<Integer>emptySet(), S, aliases);
            // si_{m-1} - so_{m-1} - 1 >= 0
            Lincons1 fieldLen = Unchanged.makeLinear(env,
                    PLPolyhedron.si(m-1), 1, PLPolyhedron.so(m-1), -1, -1);
            // Also: so_{m-1} >= 0 (path length non-negative)
            Lincons1 soNonneg = Unchanged.makeNonneg(env, PLPolyhedron.so(m-1));
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m, new Lincons1[]{fieldLen, soNonneg});
            return unch.meet(instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code putfield f}: pop value and receiver, update field.
     * Input (n, m≥2) → Output (n, m-2).
     *
     * <p>This is the most complex instruction in Def 37 — the path length of the
     * receiver and all aliased variables may increase.  The current implementation
     * returns the safe over-approximation (top over the output frame); precise
     * handling requires aliasing-based constraint propagation.
     */
    public static PLPolyhedron denotPutfield(int n, int m, AliasingState aliases) {
        // Safe over-approximation: unchanged locals/stack, no constraint on any locals
        // (We can't say anything precise without full alias information)
        return Unchanged.of(n, m, m - 2, Collections.<Integer>emptySet(),
                Collections.<Integer>emptySet(), aliases);
    }

    /**
     * {@code ifeq} / {@code ifne} (if_cmp variants): pop top of stack, branch.
     * Input (n, m) → Output (n, m-1). {@code pops=1}.
     */
    public static PLPolyhedron denotIf(int n, int m, AliasingState aliases) {
        // unchanged({}, {})
        return Unchanged.of(n, m, m - 1, Collections.<Integer>emptySet(),
                Collections.<Integer>emptySet(), aliases);
    }

    /**
     * {@code inc i c}: increment local {@code i} by constant {@code c}.
     * Input (n, m) → Output (n, m). {@code lo_i = li_i + c}.
     */
    public static PLPolyhedron denotInc(int n, int m, int i, int c, AliasingState aliases) {
        // lo_i = li_i + c  (c can be negative)
        // unchanged({i}, {})
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m);
            Set<Integer> L = Collections.singleton(i);
            PLPolyhedron unch = Unchanged.of(n, m, m, L, Collections.<Integer>emptySet(), aliases);
            // lo_i - li_i - c = 0  → lo_i - li_i + (-c) = 0
            apron.Linexpr1 incExpr = new apron.Linexpr1(env,
                    new apron.Linterm1[]{
                            new apron.Linterm1(PLPolyhedron.lo(i), new apron.MpqScalar(1)),
                            new apron.Linterm1(PLPolyhedron.li(i), new apron.MpqScalar(-1))},
                    new apron.MpqScalar(-c));
            Lincons1 incEq = new Lincons1(Lincons1.EQ, incExpr);
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m, new Lincons1[]{incEq});
            return unch.meet(instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Private helpers
    // =========================================================================

    /** {@code var ≥ 0} (sign=true) or {@code var ≤ 0} (sign=false). */
    private static Lincons1 makeZero(Environment env, String var, boolean ge) throws ApronException {
        int coeff = ge ? 1 : -1;
        apron.Linexpr1 expr = new apron.Linexpr1(env,
                new apron.Linterm1[]{new apron.Linterm1(var, new apron.MpqScalar(coeff))},
                new apron.MpqScalar(0));
        return new Lincons1(Lincons1.SUPEQ, expr);
    }
}
