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

    /**
     * Meet of two <em>owned throwaway</em> relations: returns the fresh result
     * ({@link PLPolyhedron#meet} copies, so it shares native backing with neither
     * operand) and frees both operands' native backing now. Every per-instruction
     * denotation builds an {@code Unchanged.of(...)} relation and an
     * instruction-constraint relation, meets them, and discards both — at
     * whole-jar scale this transfer runs millions of times in the summary
     * fixpoint, so leaving the two operands for Apron's GC-driven Cleaner floods
     * native RSS. Disposing them here (Apron has no GC of its own) bounds it.
     */
    private static PLPolyhedron meetFree(PLPolyhedron a, PLPolyhedron b) {
        PLPolyhedron r = a.meet(b);
        a.dispose();
        b.dispose();
        return r;
    }

    // =========================================================================
    // Instruction denotations — Def 37
    // =========================================================================

    /**
     * {@code const c}: push constant. Def 37: {@code so_m = c} if {@code c ∈ Z},
     * {@code so_m = 0} if {@code c = null}.  Input (n, m) → Output (n, m+1).
     *
     * <p>An integer constant's path length is its value (Def 24,
     * {@code len(i,µ) = i}) — it can be negative, so no {@code ≥0} is added.
     */
    public static PLPolyhedron denotConst(int n, int m, int value, boolean isNull,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m + 1);
            Set<Integer> S = Collections.singleton(m);
            PLPolyhedron unch = Unchanged.of(n, m, m + 1,
                    Collections.<Integer>emptySet(), S, localRef, stackRef, aliases);
            int c = isNull ? 0 : value;
            // so_m = c  →  so_m - c = 0
            apron.Linexpr1 expr = new apron.Linexpr1(env,
                    new apron.Linterm1[]{new apron.Linterm1(PLPolyhedron.so(m), new apron.MpqScalar(1))},
                    new apron.MpqScalar(-c));
            Lincons1 eq = new Lincons1(Lincons1.EQ, expr);
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m + 1, new Lincons1[]{eq});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Convenience: {@code const null} (path length 0), no type info. */
    public static PLPolyhedron denotConst(int n, int m, AliasingState aliases) {
        return denotConst(n, m, 0, true, null, null, aliases);
    }

    /**
     * {@code const ?}: push a scalar of <em>unknown</em> value. Input (n, m) →
     * Output (n, m+1) with the new top {@code so_m} left completely free — no
     * value equality, not even {@code ≥ 0} (a {@code float}/{@code double} or a
     * narrowed integer can be any sign). All surviving locals and stack slots are
     * unchanged. This is the sound abstraction of a floating-point literal, whose
     * path length the domain does not model.
     */
    public static PLPolyhedron denotFreshValue(int n, int m, AliasingState aliases) {
        // unchanged({}, {m}); so_m unconstrained.
        return Unchanged.of(n, m, m + 1, Collections.<Integer>emptySet(),
                Collections.singleton(m), aliases);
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
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Element-level operand-stack shuffle (swap / dup-with-burial). {@code src[i]}
     * is the input stack index copied to output position {@code i}; output depth =
     * {@code src.length}. Ties {@code so_i = si_{src[i]}} for every position whose
     * source differs from {@code i}; the surviving prefix ({@code src[i] == i})
     * stays put via the identity meet, exactly like {@link #denotDup}.
     */
    public static PLPolyhedron denotShuffle(int n, int m, int[] src, AliasingState aliases) {
        try {
            int out = src.length;
            Environment env = PLPolyhedron.buildEnv(n, m, n, out);
            Set<Integer> changed = new HashSet<>();
            for (int i = 0; i < out; i++) if (src[i] != i) changed.add(i);
            PLPolyhedron unch = Unchanged.of(n, m, out, Collections.<Integer>emptySet(), changed, aliases);
            java.util.List<Lincons1> eqs = new java.util.ArrayList<>();
            for (int i = 0; i < out; i++) {
                if (src[i] == i) continue;
                eqs.add(Unchanged.makeEq(env, PLPolyhedron.so(i), PLPolyhedron.si(src[i])));
            }
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, out, eqs.toArray(new Lincons1[0]));
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code ineg} / {@code lneg} / {@code fneg} / {@code dneg}: numeric negation of
     * the top of stack. Input (n, m) → (n, m). Exact: {@code so_{m-1} = -si_{m-1}}
     * (Def 24, {@code len(i) = i}); the value may be negative, so no {@code ≥0}.
     */
    public static PLPolyhedron denotNeg(int n, int m, AliasingState aliases) {
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m);
            Set<Integer> S = Collections.singleton(m - 1);
            PLPolyhedron unch = Unchanged.of(n, m, m, Collections.<Integer>emptySet(), S, aliases);
            // so_{m-1} + si_{m-1} = 0
            apron.Linexpr1 expr = new apron.Linexpr1(env,
                    new apron.Linterm1[]{
                            new apron.Linterm1(PLPolyhedron.so(m - 1), new apron.MpqScalar(1)),
                            new apron.Linterm1(PLPolyhedron.si(m - 1), new apron.MpqScalar(1))},
                    new apron.MpqScalar(0));
            Lincons1 eq = new Lincons1(Lincons1.EQ, expr);
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m, new Lincons1[]{eq});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Opaque unary numeric conversion (the unary analogue of {@link #denotMul}
     * with {@code topConst == null}): pop one operand, push a result whose value
     * the domain does not track. Input (n, m) → Output (n, m) with {@code so_{m-1}}
     * left free. Models every JVM conversion except the exact widening {@code i2l}
     * — floating-point crossings (no path length under IEEE rounding) and
     * narrowing integer casts {@code l2i}/{@code i2b}/{@code i2c}/{@code i2s}
     * (truncation / wrap, so {@code result != source}).
     */
    public static PLPolyhedron denotOpaqueUnary(int n, int m, AliasingState aliases) {
        // unchanged({}, {m-1}); so_{m-1} unconstrained.
        return Unchanged.of(n, m, m, Collections.<Integer>emptySet(),
                Collections.singleton(m - 1), aliases);
    }

    /**
     * {@code pop} / {@code pop2}: discard the top {@code count} stack slots.
     * Input (n, m) → Output (n, m−count): the surviving stack and all locals are
     * unchanged ({@code so_i = si_i} for {@code i < m−count}).
     */
    public static PLPolyhedron denotPop(int n, int m, int count, AliasingState aliases) {
        int out = Math.max(0, m - count);
        return Unchanged.of(n, m, out, Collections.<Integer>emptySet(),
                Collections.<Integer>emptySet(), aliases);
    }

    /**
     * {@code catch}: exception-handler entry. Spoto-Mesnard-Payet TOPLAS 2010 §5:
     * switch to the exceptional state, whose stack holds a <em>single</em> element
     * (the caught exception), the locals preserved from the throw point.
     * Input (n, m) → Output (n, 1): the whole incoming operand stack is discarded
     * and replaced by one fresh reference {@code so_0 ≥ 0} (the exception); all
     * locals are unchanged ({@code lo_j = li_j}).
     */
    public static PLPolyhedron denotCatch(int n, int m, AliasingState aliases) {
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, 1);
            // Output stack slot 0 is the fresh exception — not tied to any input slot.
            Set<Integer> S = Collections.singleton(0);
            PLPolyhedron unch = Unchanged.of(n, m, 1, Collections.<Integer>emptySet(), S, aliases);
            // so_0 >= 0 (the exception is a reference; path-length ≥ 0)
            apron.Linexpr1 expr = new apron.Linexpr1(env,
                    new apron.Linterm1[]{new apron.Linterm1(PLPolyhedron.so(0), new apron.MpqScalar(1))},
                    new apron.MpqScalar(0));
            Lincons1 geq = new Lincons1(Lincons1.SUPEQ, expr);
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, 1, new Lincons1[]{geq});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code new κ}: allocate fresh object. Def 37: {@code so_m = 1}.
     * Input (n, m) → Output (n, m+1).
     *
     * <p>Per Def 24 a freshly allocated object (all reference fields null) has
     * {@code len = 1 + max(∅) = 1} — the object itself counts for one step.
     */
    public static PLPolyhedron denotNew(int n, int m,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m + 1);
            Set<Integer> S = Collections.singleton(m);
            PLPolyhedron unch = Unchanged.of(n, m, m + 1,
                    Collections.<Integer>emptySet(), S, localRef, stackRef, aliases);
            // so_m = 1  →  so_m - 1 = 0
            apron.Linexpr1 expr = new apron.Linexpr1(env,
                    new apron.Linterm1[]{new apron.Linterm1(PLPolyhedron.so(m), new apron.MpqScalar(1))},
                    new apron.MpqScalar(-1));
            Lincons1 eq = new Lincons1(Lincons1.EQ, expr);
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m + 1, new Lincons1[]{eq});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Convenience overload without type information. */
    public static PLPolyhedron denotNew(int n, int m, AliasingState aliases) {
        return denotNew(n, m, null, null, aliases);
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
            return meetFree(unch, instr);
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
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code getfield f} of an integer field promoted to the ghost local
     * {@code ghostSlot} (the field-counter abstraction): pop the receiver reference
     * and push the field's tracked integer value {@code li_{ghostSlot}}. Input
     * {@code (n, m)} → Output {@code (n, m)} (one ref popped, one int pushed).
     * Sound only when the field-promotion gate proved every access to this field
     * goes through {@code this} (no aliased writer) — see {@code FieldGhostPromotion}.
     */
    public static PLPolyhedron denotGetfieldToGhost(int n, int m, int ghostSlot) {
        // so_{m-1} = li_{ghostSlot}; unchanged({}, {m-1})
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m);
            Set<Integer> S = Collections.singleton(m - 1);
            PLPolyhedron unch = Unchanged.of(n, m, m, Collections.<Integer>emptySet(), S, null);
            Lincons1 read = Unchanged.makeEq(env, PLPolyhedron.so(m - 1), PLPolyhedron.li(ghostSlot));
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m, new Lincons1[]{read});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code putfield f} of an integer field promoted to the ghost local
     * {@code ghostSlot}: pop the stored value and the receiver reference, writing the
     * value into the ghost. Input {@code (n, m)} → Output {@code (n, m-2)}. Modified
     * local: {@code lo_{ghostSlot} = si_{m-1}}. Counterpart of
     * {@link #denotGetfieldToGhost}; same soundness precondition.
     */
    public static PLPolyhedron denotPutfieldFromGhost(int n, int m, int ghostSlot) {
        // lo_{ghostSlot} = si_{m-1}; unchanged({ghostSlot}, {})
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m - 2);
            Set<Integer> L = Collections.singleton(ghostSlot);
            PLPolyhedron unch = Unchanged.of(n, m, m - 2, L, Collections.<Integer>emptySet(), null);
            Lincons1 write = Unchanged.makeEq(env, PLPolyhedron.lo(ghostSlot), PLPolyhedron.si(m - 1));
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m - 2, new Lincons1[]{write});
            return meetFree(unch, instr);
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
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code sub}: pop two integers, push their difference.
     * Input (n, m) → Output (n, m-1). {@code so_{m-2} = si_{m-2} - si_{m-1}}.
     *
     * <p>Exact (integer subtraction is deterministic). Unlike {@code add} the
     * result may be negative — no non-negativity is forced, since the
     * path-length of an integer is its value (Def 24, integer case), not a
     * reference length. This is what lets a down-counting loop {@code i = i - k}
     * with {@code k ≥ 1} expose a well-founded decrease on {@code i}.
     */
    public static PLPolyhedron denotSub(int n, int m, AliasingState aliases) {
        // so_{m-2} = si_{m-2} - si_{m-1}
        // unchanged({}, {m-2})  — m-2 is excluded since the instruction writes it
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m - 1);
            Set<Integer> S = Collections.singleton(m - 2);
            PLPolyhedron unch = Unchanged.of(n, m, m - 1, Collections.<Integer>emptySet(), S, aliases);
            // so_{m-2} - si_{m-2} + si_{m-1} = 0
            apron.Linexpr1 diffExpr = new apron.Linexpr1(env,
                    new apron.Linterm1[]{
                            new apron.Linterm1(PLPolyhedron.so(m-2), new apron.MpqScalar(1)),
                            new apron.Linterm1(PLPolyhedron.si(m-2), new apron.MpqScalar(-1)),
                            new apron.Linterm1(PLPolyhedron.si(m-1), new apron.MpqScalar(1))},
                    new apron.MpqScalar(0));
            Lincons1 subEq = new Lincons1(Lincons1.EQ, diffExpr);
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m - 1, new Lincons1[]{subEq});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code mul}: pop two integers, push their product.
     * Input (n, m) → Output (n, m-1).
     *
     * <p>Multiplication is non-linear, so the polyhedral domain can represent it
     * exactly only when an operand is a known constant {@code c} (the top operand,
     * pushed right before the {@code mul}): then {@code so_{m-2} = c * si_{m-2}}.
     * When {@code topConst} is {@code null} the product is non-linear and the
     * result is left a free integer (sound over-approximation: the two operands are
     * popped, the new top is unconstrained).
     */
    public static PLPolyhedron denotMul(int n, int m, Integer topConst) {
        try {
            Set<Integer> S = Collections.singleton(m - 2);
            PLPolyhedron unch = Unchanged.of(n, m, m - 1, Collections.<Integer>emptySet(), S, null);
            if (topConst == null) {
                return unch; // non-linear: result free
            }
            Environment env = PLPolyhedron.buildEnv(n, m, n, m - 1);
            // so_{m-2} = c * si_{m-2}  →  so_{m-2} - c*si_{m-2} = 0
            apron.Linexpr1 mulExpr = new apron.Linexpr1(env,
                    new apron.Linterm1[]{
                            new apron.Linterm1(PLPolyhedron.so(m-2), new apron.MpqScalar(1)),
                            new apron.Linterm1(PLPolyhedron.si(m-2), new apron.MpqScalar(-topConst.intValue()))},
                    new apron.MpqScalar(0));
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m - 1,
                    new Lincons1[]{new Lincons1(Lincons1.EQ, mulExpr)});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code div}: pop two integers, push their quotient. Input (n, m) → (n, m-1).
     *
     * <p>Constrained only when the divisor (the top operand) is a known
     * <em>positive</em> constant {@code c}; otherwise the result is left free
     * (sound over-approximation), as it is when {@code topConst} is {@code null}
     * or {@code <= 0}.
     *
     * <p>The shape of the bound depends on the rounding mode:
     * <ul>
     *   <li>{@code floorDivision == true} — the operation rounds toward
     *       <em>negative infinity</em> for every sign (an arithmetic right shift
     *       {@code ishr}, or an {@code idiv} whose dividend is statically known to
     *       be non-negative). Then {@code so = floor(si/c)} exactly:
     *       {@code c*so_{m-2} <= si_{m-2} <= c*so_{m-2} + (c-1)}. The strict lower
     *       bound {@code c*so <= si} exposes the geometric decrease of
     *       {@code while (i > 0) i = i / 2}.</li>
     *   <li>{@code floorDivision == false} — a raw {@code idiv}, which truncates
     *       <em>toward zero</em>. For a negative dividend the floor bound is
     *       <strong>unsound</strong> (it excludes the real transition, e.g.
     *       {@code (-1)/2 == 0} while {@code c*so <= -1} forces {@code so <= -1}).
     *       We emit instead the sign-agnostic envelope that brackets truncation
     *       for both signs: {@code si_{m-2} - (c-1) <= c*so_{m-2} <= si_{m-2} + (c-1)}.
     *       This is sound but loses the strictness needed to rank
     *       {@code while (i > 0) i = i / 2} unless the dividend's sign is known.</li>
     * </ul>
     */
    public static PLPolyhedron denotDiv(int n, int m, Integer topConst, boolean floorDivision) {
        try {
            Set<Integer> S = Collections.singleton(m - 2);
            PLPolyhedron unch = Unchanged.of(n, m, m - 1, Collections.<Integer>emptySet(), S, null);
            if (topConst == null || topConst.intValue() <= 0) {
                return unch; // unknown / non-positive divisor: result free
            }
            int c = topConst.intValue();
            Environment env = PLPolyhedron.buildEnv(n, m, n, m - 1);
            Lincons1[] cons;
            if (floorDivision) {
                // floor: c*so_{m-2} <= si_{m-2} <= c*so_{m-2} + (c-1)
                // lower: si_{m-2} - c*so_{m-2} >= 0
                apron.Linexpr1 lo = new apron.Linexpr1(env,
                        new apron.Linterm1[]{
                                new apron.Linterm1(PLPolyhedron.si(m-2), new apron.MpqScalar(1)),
                                new apron.Linterm1(PLPolyhedron.so(m-2), new apron.MpqScalar(-c))},
                        new apron.MpqScalar(0));
                // upper: c*so_{m-2} + (c-1) - si_{m-2} >= 0
                apron.Linexpr1 hi = new apron.Linexpr1(env,
                        new apron.Linterm1[]{
                                new apron.Linterm1(PLPolyhedron.so(m-2), new apron.MpqScalar(c)),
                                new apron.Linterm1(PLPolyhedron.si(m-2), new apron.MpqScalar(-1))},
                        new apron.MpqScalar(c - 1));
                cons = new Lincons1[]{new Lincons1(Lincons1.SUPEQ, lo), new Lincons1(Lincons1.SUPEQ, hi)};
            } else {
                // truncation toward zero, sound for both signs:
                //   si_{m-2} - (c-1) <= c*so_{m-2} <= si_{m-2} + (c-1)
                // lower: c*so_{m-2} - si_{m-2} + (c-1) >= 0
                apron.Linexpr1 lo = new apron.Linexpr1(env,
                        new apron.Linterm1[]{
                                new apron.Linterm1(PLPolyhedron.so(m-2), new apron.MpqScalar(c)),
                                new apron.Linterm1(PLPolyhedron.si(m-2), new apron.MpqScalar(-1))},
                        new apron.MpqScalar(c - 1));
                // upper: si_{m-2} - c*so_{m-2} + (c-1) >= 0
                apron.Linexpr1 hi = new apron.Linexpr1(env,
                        new apron.Linterm1[]{
                                new apron.Linterm1(PLPolyhedron.si(m-2), new apron.MpqScalar(1)),
                                new apron.Linterm1(PLPolyhedron.so(m-2), new apron.MpqScalar(-c))},
                        new apron.MpqScalar(c - 1));
                cons = new Lincons1[]{new Lincons1(Lincons1.SUPEQ, lo), new Lincons1(Lincons1.SUPEQ, hi)};
            }
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m - 1, cons);
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code getfield f}: pop reference, push field value. Input (n, m) → (n, m).
     * Def 37, three cases:
     * <ul>
     *   <li>{@code f} integer type → no constraint on the new top (its value is
     *       a free integer);</li>
     *   <li>{@code f} reference, receiver <em>might be cyclical</em> →
     *       {@code so_{m-1} ≤ si_{m-1}} (non-strict);</li>
     *   <li>{@code f} reference, receiver <em>cannot be cyclical</em> →
     *       {@code so_{m-1} ≤ si_{m-1} − 1} (strict decrease — the key to
     *       termination of list/tree traversals).</li>
     * </ul>
     */
    public static PLPolyhedron denotGetfield(int n, int m,
            boolean fieldIsInteger, boolean receiverMightBeCyclic,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m);
            Set<Integer> S = Collections.singleton(m - 1);
            PLPolyhedron unch = Unchanged.of(n, m, m,
                    Collections.<Integer>emptySet(), S, localRef, stackRef, aliases);
            if (fieldIsInteger) {
                // integer field value is a free integer — no constraint on so_{m-1}
                return unch;
            }
            java.util.List<Lincons1> cs = new java.util.ArrayList<Lincons1>();
            // so_{m-1} >= 0  (reference path length, Def 24)
            cs.add(Unchanged.makeNonneg(env, PLPolyhedron.so(m - 1)));
            if (receiverMightBeCyclic) {
                // si_{m-1} - so_{m-1} >= 0   (so_{m-1} <= si_{m-1})
                cs.add(Unchanged.makeLinear(env, PLPolyhedron.si(m-1), 1, PLPolyhedron.so(m-1), -1, 0));
            } else {
                // si_{m-1} - so_{m-1} - 1 >= 0   (so_{m-1} <= si_{m-1} - 1)
                cs.add(Unchanged.makeLinear(env, PLPolyhedron.si(m-1), 1, PLPolyhedron.so(m-1), -1, -1));
            }
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m, cs.toArray(new Lincons1[0]));
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Convenience: reference field, receiver not cyclical (strict decrease). */
    public static PLPolyhedron denotGetfield(int n, int m, AliasingState aliases) {
        return denotGetfield(n, m, false, false, null, null, aliases);
    }

    /**
     * {@code putfield f}: pop value {@code s_{m-1}} and receiver {@code s_{m-2}},
     * write the value into field {@code f} of the receiver. Input (n, m≥2) → (n, m-2).
     *
     * <p>Def 37, the most complex instruction:
     * <ul>
     *   <li>{@code f} integer type → {@code Unchanged(n, m-2)} (no heap shape change);</li>
     *   <li>receiver {@code s_{m-2}} <em>might share</em> with value {@code s_{m-1}}
     *       (a cycle might be built) → {@code Unchanged(L,S)} only; the path length of
     *       every variable that <em>can</em> share with the receiver is left
     *       unconstrained (might become ∞);</li>
     *   <li>otherwise → {@code Unchanged(L,S)} plus the growth bounds
     *       {@code li_i + si_{m-1} ≥ lo_i} and {@code si_i + si_{m-1} ≥ so_i} for the
     *       variables {@code i ∉ L / i ∉ S} that can share with the receiver.</li>
     * </ul>
     * Here {@code L}/{@code S} are the locals / surviving stack positions that
     * <em>cannot</em> share with the receiver {@code s_{m-2}} at this point.
     *
     * @param nonSharingLocals set {@code L}: local indices that cannot share with the receiver
     * @param nonSharingStack  set {@code S}: stack indices {@code <m-2} that cannot share
     * @param receiverMightShareValue whether {@code s_{m-2}} might share with {@code s_{m-1}}
     */
    public static PLPolyhedron denotPutfield(int n, int m,
            boolean fieldIsInteger, boolean receiverMightShareValue,
            Set<Integer> nonSharingLocals, Set<Integer> nonSharingStack,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m - 2);
            if (fieldIsInteger) {
                return Unchanged.of(n, m, m - 2, Collections.<Integer>emptySet(),
                        Collections.<Integer>emptySet(), localRef, stackRef, aliases);
            }
            // "modified" = complement of L / S → variables that CAN share with the receiver.
            Set<Integer> modLocals = new HashSet<Integer>();
            for (int i = 0; i < n; i++) {
                if (nonSharingLocals == null || !nonSharingLocals.contains(i)) modLocals.add(i);
            }
            Set<Integer> modStack = new HashSet<Integer>();
            for (int k = 0; k < m - 2; k++) {
                if (nonSharingStack == null || !nonSharingStack.contains(k)) modStack.add(k);
            }
            PLPolyhedron base = Unchanged.of(n, m, m - 2, modLocals, modStack,
                    localRef, stackRef, aliases);
            if (receiverMightShareValue) {
                // cycle might be built: affected variables left unconstrained
                return base;
            }
            java.util.List<Lincons1> cs = new java.util.ArrayList<Lincons1>();
            for (int i = 0; i < n; i++) {
                if (modLocals.contains(i)) {
                    // li_i + si_{m-1} >= lo_i
                    cs.add(growth(env, PLPolyhedron.li(i), PLPolyhedron.si(m-1), PLPolyhedron.lo(i)));
                }
            }
            for (int i = 0; i < m - 2; i++) {
                if (modStack.contains(i)) {
                    // si_i + si_{m-1} >= so_i
                    cs.add(growth(env, PLPolyhedron.si(i), PLPolyhedron.si(m-1), PLPolyhedron.so(i)));
                }
            }
            if (cs.isEmpty()) return base;
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m - 2, cs.toArray(new Lincons1[0]));
            return meetFree(base, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Arrays — Spoto-Mesnard-Payet TOPLAS 2010, footnote 2 (p.32): an array's
    // path-length is the length of the array.
    // =========================================================================

    /**
     * {@code arraylength}: pop array reference, push its length. Input (n,m) → (n,m).
     * The array's path-length <em>is</em> its length, so the pushed int equals the
     * popped reference's path-length: {@code so_{m-1} = si_{m-1}} (and {@code ≥ 0}).
     * This identity makes an {@code i < a.length} loop rankable (a.length is the
     * array's loop-invariant, non-negative path-length).
     */
    public static PLPolyhedron denotArrayLength(int n, int m,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m);
            Set<Integer> S = Collections.singleton(m - 1);
            PLPolyhedron unch = Unchanged.of(n, m, m,
                    Collections.<Integer>emptySet(), S, localRef, stackRef, aliases);
            Lincons1 eq = Unchanged.makeEq(env, PLPolyhedron.so(m - 1), PLPolyhedron.si(m - 1));
            Lincons1 nn = Unchanged.makeNonneg(env, PLPolyhedron.so(m - 1));
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m, new Lincons1[]{eq, nn});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code newarray}/{@code anewarray}/{@code multianewarray}: pop {@code dims}
     * length operands, push the new array reference. Input (n,m) → (n, m-dims+1).
     * The new array's path-length equals the outermost requested length (the
     * deepest count on the stack, {@code si_{m-dims}}): {@code so_{m-dims} =
     * si_{m-dims}} and {@code ≥ 0}.
     */
    public static PLPolyhedron denotNewArray(int n, int m, int dims,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        try {
            int out = m - dims + 1;
            int top = out - 1;                       // = m - dims
            Environment env = PLPolyhedron.buildEnv(n, m, n, out);
            Set<Integer> S = Collections.singleton(top);
            PLPolyhedron unch = Unchanged.of(n, m, out,
                    Collections.<Integer>emptySet(), S, localRef, stackRef, aliases);
            Lincons1 eq = Unchanged.makeEq(env, PLPolyhedron.so(top), PLPolyhedron.si(top));
            Lincons1 nn = Unchanged.makeNonneg(env, PLPolyhedron.so(top));
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, out, new Lincons1[]{eq, nn});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Array element load ({@code i/l/f/d/b/c/s/a aload}): pop index and array,
     * push element. Input (n,m) → (n,m-1). The element is not bounded by the
     * array's length, so the new top is left free — a free integer for a
     * primitive element, a fresh non-negative reference for {@code aaload}.
     */
    public static PLPolyhedron denotArrayLoad(int n, int m, boolean referenceElement,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        try {
            int out = m - 1;
            int top = out - 1;                       // = m - 2
            Set<Integer> S = Collections.singleton(top);
            PLPolyhedron unch = Unchanged.of(n, m, out,
                    Collections.<Integer>emptySet(), S, localRef, stackRef, aliases);
            if (!referenceElement) return unch;      // free integer element
            Environment env = PLPolyhedron.buildEnv(n, m, n, out);
            Lincons1 nn = Unchanged.makeNonneg(env, PLPolyhedron.so(top));
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, out, new Lincons1[]{nn});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Array element store ({@code i/l/f/d/b/c/s/a astore}): pop value, index and
     * array. Input (n,m) → (n,m-3). Storing into an existing slot does not change
     * the array's length, so every surviving stack slot and local is unchanged.
     */
    public static PLPolyhedron denotArrayStore(int n, int m,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        return Unchanged.of(n, m, Math.max(0, m - 3),
                Collections.<Integer>emptySet(), Collections.<Integer>emptySet(),
                localRef, stackRef, aliases);
    }

    /**
     * {@code getstatic f}: push the static field value (pops nothing).
     * Input (n,m) → (n,m+1). Left free — a free integer for a primitive field, a
     * fresh non-negative reference otherwise. A static field is not a fixed bound,
     * so it must not be modelled as a constant.
     */
    public static PLPolyhedron denotGetStatic(int n, int m, boolean primitive,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        try {
            Set<Integer> S = Collections.singleton(m);
            PLPolyhedron unch = Unchanged.of(n, m, m + 1,
                    Collections.<Integer>emptySet(), S, localRef, stackRef, aliases);
            if (primitive) return unch;              // free integer
            Environment env = PLPolyhedron.buildEnv(n, m, n, m + 1);
            Lincons1 nn = Unchanged.makeNonneg(env, PLPolyhedron.so(m));
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m + 1, new Lincons1[]{nn});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code putstatic f}: pop a value into a static field. Input (n,m) → (n,m-1).
     * No stack/local path-length changes; survivors unchanged.
     */
    public static PLPolyhedron denotPutStatic(int n, int m,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        return Unchanged.of(n, m, Math.max(0, m - 1),
                Collections.<Integer>emptySet(), Collections.<Integer>emptySet(),
                localRef, stackRef, aliases);
    }

    /**
     * {@code ifeq of type t}: pop top, branch when it is null/zero.
     * Def 37: {@code Unchanged(n, m-1) ∪ {si_{m-1} = 0}}.
     */
    public static PLPolyhedron denotIfeq(int n, int m,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        try {
            Environment env = PLPolyhedron.buildEnv(n, m, n, m - 1);
            PLPolyhedron unch = Unchanged.of(n, m, m - 1,
                    Collections.<Integer>emptySet(), Collections.<Integer>emptySet(),
                    localRef, stackRef, aliases);
            apron.Linexpr1 expr = new apron.Linexpr1(env,
                    new apron.Linterm1[]{new apron.Linterm1(PLPolyhedron.si(m-1), new apron.MpqScalar(1))},
                    new apron.MpqScalar(0));
            Lincons1 eq = new Lincons1(Lincons1.EQ, expr);
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m - 1, new Lincons1[]{eq});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * {@code ifne of type t}: pop top, branch when it is non-null/non-zero.
     * Def 37: {@code Unchanged(n, m-1) ∪ {si_{m-1} ≥ 1}} when the popped operand
     * is known to have path-length {@code ≥ 1} — i.e. {@code topGeOne}: a non-null
     * reference (length ≥ 1) OR a strictly-positive int on this branch (the
     * {@code i > 0} guard of a signed compare-to-zero). Otherwise no extra
     * constraint is added.
     */
    public static PLPolyhedron denotIfne(int n, int m, boolean topGeOne,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        try {
            PLPolyhedron unch = Unchanged.of(n, m, m - 1,
                    Collections.<Integer>emptySet(), Collections.<Integer>emptySet(),
                    localRef, stackRef, aliases);
            if (!topGeOne) return unch;
            Environment env = PLPolyhedron.buildEnv(n, m, n, m - 1);
            // si_{m-1} >= 1  →  si_{m-1} - 1 >= 0
            apron.Linexpr1 expr = new apron.Linexpr1(env,
                    new apron.Linterm1[]{new apron.Linterm1(PLPolyhedron.si(m-1), new apron.MpqScalar(1))},
                    new apron.MpqScalar(-1));
            Lincons1 ge = new Lincons1(Lincons1.SUPEQ, expr);
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m - 1, new Lincons1[]{ge});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Complementary edge of a signed compare-to-zero ({@code i ≤ 0}, the {@code else}
     * of {@code if (i > 0)}): {@code Unchanged(n, m-1) ∧ {si_{m-1} ≤ 0}}. The popped
     * operand is always an int (integer path-length = value), so {@code ≤ 0} is sound;
     * it is the negation of {@link #denotIfne}'s {@code si ≥ 1} guard, keeping the
     * false branch precise (e.g. the {@code x ≤ 0} guard of {@code multiphase}'s else).
     */
    public static PLPolyhedron denotIfTopNonPositive(int n, int m,
            boolean[] localRef, boolean[] stackRef, AliasingState aliases) {
        try {
            PLPolyhedron unch = Unchanged.of(n, m, m - 1,
                    Collections.<Integer>emptySet(), Collections.<Integer>emptySet(),
                    localRef, stackRef, aliases);
            Environment env = PLPolyhedron.buildEnv(n, m, n, m - 1);
            // si_{m-1} ≤ 0  →  -si_{m-1} ≥ 0
            apron.Linexpr1 expr = new apron.Linexpr1(env,
                    new apron.Linterm1[]{new apron.Linterm1(PLPolyhedron.si(m-1), new apron.MpqScalar(-1))},
                    new apron.MpqScalar(0));
            Lincons1 le = new Lincons1(Lincons1.SUPEQ, expr);
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m - 1, new Lincons1[]{le});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Relation a (signed) integer comparison asserts on its branch edge. */
    public enum IfCmpOp { EQ, NE, LT, LE, GT, GE }

    /**
     * {@code if_icmpXX}: compare the two top integers ({@code value1 = si_{m-2}},
     * {@code value2 = si_{m-1}}), pop both. On the edge where {@code value1 OP
     * value2} holds, inject that relation between the operands' path-lengths
     * (integer path-length = value, TOPLAS 2010). This is what lets an up-counter
     * {@code for (i = 0; i < n; i++)} rank on the measure {@code n − i}: the
     * loop edge carries {@code i ≤ n − 1}. {@code NE} is not convex, so it adds no
     * constraint.
     *
     * @param op the relation that holds on this edge (the importer passes the
     *           taken op on the branch edge, its negation on the fall edge)
     */
    public static PLPolyhedron denotIfcmp(int n, int m, IfCmpOp op) {
        try {
            PLPolyhedron unch = Unchanged.of(n, m, m - 2,
                    Collections.<Integer>emptySet(), Collections.<Integer>emptySet(), null);
            if (m < 2 || op == IfCmpOp.NE) return unch;
            Environment env = PLPolyhedron.buildEnv(n, m, n, m - 2);
            String a = PLPolyhedron.si(m - 2);  // value1
            String b = PLPolyhedron.si(m - 1);  // value2
            // Encode value1 OP value2 as a single linear inequality a·1 + b·(-1) + k ≥ 0
            // (or an equality for EQ).
            Lincons1 c;
            switch (op) {
                case LT: c = ineq(env, b, a, -1); break;  // a ≤ b−1  ↔  b − a − 1 ≥ 0
                case LE: c = ineq(env, b, a, 0);  break;  // a ≤ b
                case GT: c = ineq(env, a, b, -1); break;  // a ≥ b+1  ↔  a − b − 1 ≥ 0
                case GE: c = ineq(env, a, b, 0);  break;  // a ≥ b
                case EQ: c = Unchanged.makeEq(env, a, b); break;
                default: return unch;
            }
            PLPolyhedron instr = PLPolyhedron.of(n, m, n, m - 2, new Lincons1[]{c});
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** {@code hi − lo + k ≥ 0}. */
    private static Lincons1 ineq(Environment env, String hi, String lo, int k) throws ApronException {
        apron.Linexpr1 expr = new apron.Linexpr1(env,
                new apron.Linterm1[]{
                        new apron.Linterm1(hi, new apron.MpqScalar(1)),
                        new apron.Linterm1(lo, new apron.MpqScalar(-1))},
                new apron.MpqScalar(k));
        return new Lincons1(Lincons1.SUPEQ, expr);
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
            return meetFree(unch, instr);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Private helpers
    // =========================================================================

    /** {@code a + b − c ≥ 0}, i.e. {@code a + b ≥ c} (putfield growth bound). */
    private static Lincons1 growth(Environment env, String a, String b, String c)
            throws ApronException {
        apron.Linexpr1 expr = new apron.Linexpr1(env,
                new apron.Linterm1[]{
                        new apron.Linterm1(a, new apron.MpqScalar(1)),
                        new apron.Linterm1(b, new apron.MpqScalar(1)),
                        new apron.Linterm1(c, new apron.MpqScalar(-1))},
                new apron.MpqScalar(0));
        return new Lincons1(Lincons1.SUPEQ, expr);
    }
}
