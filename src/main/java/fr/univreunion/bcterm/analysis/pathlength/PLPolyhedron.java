package fr.univreunion.bcterm.analysis.pathlength;

import java.util.ArrayList;
import java.util.List;

import apron.Abs0Bridge;
import apron.Abstract0;
import apron.Abstract1;
import apron.ApronException;
import apron.Coeff;
import apron.Dimchange;
import apron.Dimperm;
import apron.Environment;
import apron.Lincons1;
import apron.Linexpr1;
import apron.Linterm1;
import apron.Manager;
import apron.MpqScalar;
import apron.Polka;
import apron.Scalar;
import gmp.Mpq;

/**
 * Path-length polyhedron {@code 𝕡𝕝_{l_i, s_i → l_o, s_o}} relating input and
 * output integer variables (one per heap variable, encoding the length of
 * the longest path of pointers reachable from it).
 *
 * <p>Def 29 of Spoto-Mesnard-Payet TOPLAS 2010, p.30:
 * <blockquote>
 *   {@code 𝕡𝕝_{l_i,s_i → l_o,s_o}} is the set of closed convex polyhedra
 *   over the variables {@code l_0^i, …, l_{n-1}^i, s_0^i, …, s_{m-1}^i,
 *   l_0^o, …, l_{n-1}^o, s_0^o, …, s_{m'-1}^o} built from constraints of
 *   the form {@code α_1 v_1 + … + α_k v_k ≤ β}.
 * </blockquote>
 *
 * <p>Variable naming convention:
 * <ul>
 *   <li>{@code "li" + k} — input local k ({@code l_k^i}, 0 ≤ k &lt; li)</li>
 *   <li>{@code "si" + k} — input stack k ({@code s_k^i}, 0 ≤ k &lt; si)</li>
 *   <li>{@code "lo" + k} — output local k ({@code l_k^o}, 0 ≤ k &lt; lo)</li>
 *   <li>{@code "so" + k} — output stack k ({@code s_k^o}, 0 ≤ k &lt; so)</li>
 * </ul>
 * Temporaries used in {@link #seqCompose}: {@code "tl" + k}, {@code "ts" + k}.
 *
 * <p>Backed by Apron's {@code Polka(false)} (loose polyhedra). Widening uses
 * Bagnara et al. 2005 (Apron's built-in {@code widening}).
 */
public final class PLPolyhedron {

    /**
     * Per-thread Apron manager. NewPolka is reentrant <em>only</em> with one
     * manager per thread (a single shared manager carries native exception/result
     * state and is not concurrency-safe); a per-thread manager was verified to give
     * byte-identical results under concurrency, including cross-thread reads/copies
     * of values built by another thread's manager. This is the prerequisite for the
     * multicore export (T2): each worker thread operates on its own manager.
     */
    private static final ThreadLocal<Manager> MGR_TL =
            ThreadLocal.withInitial(() -> new Polka(false));

    /** The current thread's Apron manager (see {@link #MGR_TL}). */
    public static Manager mgr() { return MGR_TL.get(); }

    /** Diagnostic: largest joint-environment dimension seen in seqCompose (-Dbcterm.dimProbe). */
    private static final boolean DIM_PROBE = Boolean.getBoolean("bcterm.dimProbe");
    private static volatile int MAX_DIM_SEEN = 0;

    /** Within-method native-memory pacing: System.gc() every N composes (0 = off). */
    private static final int GC_EVERY_COMPOSES = Integer.getInteger("bcterm.gcEveryComposes", 0).intValue();
    // Atomic: seqCompose may run under the export pool, and a torn/lost non-volatile
    // increment would skew the GC pacing this counter drives.
    private static final java.util.concurrent.atomic.AtomicLong COMPOSES =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * Meet over the §8-capped frame instead of the full one (-Dbcterm.thinMeet). The cap forgets
     * high-index locals but Apron's {@code forget} keeps their (now ⊤) dimensions, so the hottest
     * op — {@code meet} — runs over the full wide frame; the profile attributes 93% of meet time to
     * joint envs ≥49 dims that are mostly such topped locals. Dropping them <em>before</em> the meet
     * (they are ⊤ on at least one operand, so the projection yields the same low-dim consequences as
     * the cap's later forget) shrinks the meet to the small capped env, then the result is re-expanded
     * to the full frame with the high locals re-added as ⊤. Sound (exact ⊑ thin); verified at
     * whole-jar scale (Kitten 1201 methods, 0 verdict regression, +1 method proven), so default ON;
     * disable with {@code -Dbcterm.thinMeet=false}. See {@link #seqCompose}.
     *
     * <p>Non-final and package-visible so the equivalence test can A/B both paths in one JVM
     * (the property sets the default; production reads it once and never flips it).
     */
    static boolean THIN_MEET = Boolean.parseBoolean(System.getProperty("bcterm.thinMeet", "true"));

    /**
     * Abstract0 (integer-dimension) composition fast path (-Dbcterm.abs0Compose, default OFF).
     * The default {@link #seqCompose} drives Apron at the {@link Abstract1} level, where every
     * {@code renameCopy}/{@code changeEnvironment} re-derives its dimension map from the variable
     * <em>names</em> ({@code StringVar.compareTo}, {@code Environment.rename}/{@code dimchange2}) —
     * the dominant leaf in the whole-jar path-length profile. But the entire map sequence of a
     * composition depends only on the six dimension counts {@code (li, si, lo, so, other.lo,
     * other.so)} (plus the thin flag), which recur across the fixpoint. This path memoises the
     * exact {@code Dimperm}/{@code Dimchange} objects Apron itself computes from the (memoised)
     * environments into a {@link ComposePlan} and replays them once at the {@code Abstract0}
     * level, so the per-compose name resolution vanishes while the native polyhedral math is
     * byte-for-byte the same one the Abstract1 ops would have driven. On by default — verdicts
     * are byte-identical on Kitten, scrabbly and tpdb_julia09 (benchmarks/abs0_compose_gate.sh)
     * while the PL phase drops by the whole name-resolution cost; disable with
     * {@code -Dbcterm.abs0Compose=false} to fall back to the Abstract1 path.
     *
     * <p>Non-final/package-visible so the equivalence test can A/B both paths in one JVM.
     */
    static boolean ABS0_COMPOSE = Boolean.parseBoolean(System.getProperty("bcterm.abs0Compose", "true"));

    /**
     * Diagnostic profile of seqCompose (-Dbcterm.composeProfile). Splits the hot path into the
     * name-resolution ops an Abstract0 (int-dimension) rewrite would remove — {@code rename} and
     * {@code lift} (changeEnvironment add-dims, a pure name diff) — versus the intrinsic polyhedral
     * math it cannot help: {@code meet} and {@code project} (removing temporaries = double-description
     * work). If rename+lift is a small fraction of the total, the risky Abstract0 rewrite of the
     * sound numeric core buys almost nothing. Reported once at JVM shutdown.
     */
    private static final boolean COMPOSE_PROFILE = Boolean.getBoolean("bcterm.composeProfile");
    private static final java.util.concurrent.atomic.AtomicLong PROF_CALLS = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong PROF_RENAME = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong PROF_LIFT = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong PROF_MEET = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong PROF_PROJECT = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong PROF_CAP = new java.util.concurrent.atomic.AtomicLong();
    /** meet time and call count bucketed by joint-env width band, to see if meet cost lives in wide frames. */
    private static final int[] PROF_BANDS = {8, 12, 16, 24, 32, 48, 64, Integer.MAX_VALUE};
    private static final java.util.concurrent.atomic.AtomicLong[] PROF_MEET_BY_DIM = newBandArray();
    private static final java.util.concurrent.atomic.AtomicLong[] PROF_CALLS_BY_DIM = newBandArray();
    private static java.util.concurrent.atomic.AtomicLong[] newBandArray() {
        java.util.concurrent.atomic.AtomicLong[] a = new java.util.concurrent.atomic.AtomicLong[PROF_BANDS.length];
        for (int i = 0; i < a.length; i++) a[i] = new java.util.concurrent.atomic.AtomicLong();
        return a;
    }
    private static int profBand(int jdim) {
        for (int i = 0; i < PROF_BANDS.length; i++) if (jdim <= PROF_BANDS[i]) return i;
        return PROF_BANDS.length - 1;
    }
    static {
        if (COMPOSE_PROFILE) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                long calls = PROF_CALLS.get();
                if (calls == 0) return;
                long rn = PROF_RENAME.get(), lf = PROF_LIFT.get(), mt = PROF_MEET.get(),
                     pj = PROF_PROJECT.get(), cp = PROF_CAP.get();
                long tot = rn + lf + mt + pj + cp;
                long nameOps = rn + lf;   // exactly what an Abstract0 dim-index rewrite removes
                System.err.printf("[composeProfile] %d calls; rename=%.1fs lift=%.1fs meet=%.1fs project=%.1fs cap=%.1fs%n",
                        calls, rn/1e9, lf/1e9, mt/1e9, pj/1e9, cp/1e9);
                System.err.printf("[composeProfile] name-resolution ops (rename+lift) = %.1fs / %.1fs total = %.1f%% (Abstract0 ceiling)%n",
                        nameOps/1e9, tot/1e9, tot == 0 ? 0.0 : 100.0 * nameOps / tot);
                System.err.println("[composeProfile] meet time by joint-env width (maxLocalsTracked="
                        + Integer.getInteger("bcterm.maxLocalsTracked", 8) + "):");
                int prev = 0;
                for (int i = 0; i < PROF_BANDS.length; i++) {
                    long ms = PROF_MEET_BY_DIM[i].get(), c = PROF_CALLS_BY_DIM[i].get();
                    String hi = PROF_BANDS[i] == Integer.MAX_VALUE ? "+" : String.valueOf(PROF_BANDS[i]);
                    System.err.printf("    dim %3d..%-3s : meet=%6.1fs  calls=%-8d  (%.1f%% of meet)%n",
                            prev + 1, hi, ms/1e9, c, mt == 0 ? 0.0 : 100.0 * ms / mt);
                    prev = PROF_BANDS[i] == Integer.MAX_VALUE ? prev : PROF_BANDS[i];
                }
            }, "composeProfile-report"));
        }
    }

    /**
     * Worst-case dimensionality cap (Spoto-Mesnard-Payet TOPLAS 2010, §8, impl. note 4):
     * <blockquote>"When the complexity of the operations over the polyhedra explodes (for
     * instance because of a high number of local variables) a worst-case assumption is made,
     * that is, the path-length of the highest variables is not approximated."</blockquote>
     *
     * <p>{@code LOCALS_TRACKED} is the number of low-index local slots whose path length is
     * tracked precisely; locals of index ≥ this are "not approximated" — left ⊤ (forgotten).
     * Convex-polyhedra cost (Polka's double description) is worst-case exponential in the
     * number of <em>interacting</em> constrained dimensions, and a method's relation is met,
     * joined and (above all) sequentially composed thousands of times during the summary
     * fixpoint — at whole-jar scale a wide local frame makes these allocate giant native
     * polyhedra by the million, exhausting RAM. Bounding the constrained locals to the low-K
     * block keeps every polyhedron sparse, so cost stays linear in the (small) frame instead
     * of exponential. This is exactly the cap JULIA applies on top of PPL's deterministic free.
     *
     * <p>Sound: {@code forget} over-approximates the relation (it can only add points), and an
     * over-approximated transition relation is still well founded if its bounding relation is —
     * so a proof remains valid; the only cost is precision (a loop whose ranking argument lives
     * in a high local slot becomes UNKNOWN rather than unsoundly proven). Ranking counters
     * almost always sit in low slots (loop variables, leading parameters), so the corpus is
     * unaffected. Tunable via {@code -Dbcterm.maxLocalsTracked}; 0 or negative disables the cap.
     */
    static final int LOCALS_TRACKED = Integer.getInteger("bcterm.maxLocalsTracked", 8).intValue();

    /**
     * Forgets (tops-out) every input/output local of index ≥ {@link #LOCALS_TRACKED} present
     * in {@code a}, bounding the constrained-dimension count and hence polyhedral cost. Operates
     * in place on an <em>owned</em> scratch abstract (Apron's {@code forget} frees the superseded
     * native representation synchronously in C). {@code liCount}/{@code loCount} are the input and
     * output local counts of {@code a}'s frame (stack slots are inherently few and left tracked).
     */
    private static void capLocalsInPlace(Abstract1 a, int liCount, int loCount) throws ApronException {
        final int k = LOCALS_TRACKED;
        if (k <= 0) return;
        List<String> drop = null;
        for (int j = k; j < liCount; j++) { if (drop == null) drop = new ArrayList<String>(); drop.add("li" + j); }
        for (int j = k; j < loCount; j++) { if (drop == null) drop = new ArrayList<String>(); drop.add("lo" + j); }
        if (drop != null) a.forget(mgr(), drop.toArray(new String[0]), false);
    }

    final int li;  // input locals count
    final int si;  // input stack count
    final int lo;  // output locals count
    final int so;  // output stack count
    final Abstract1 abs;

    PLPolyhedron(int li, int si, int lo, int so, Abstract1 abs) {
        this.li = li; this.si = si; this.lo = lo; this.so = so; this.abs = abs;
    }

    // =========================================================================
    // Static factories
    // =========================================================================

    /** Universe (⊤ = no constraints — most imprecise). */
    public static PLPolyhedron top(int li, int si, int lo, int so) {
        try {
            return new PLPolyhedron(li, si, lo, so,
                    new Abstract1(mgr(), buildEnv(li, si, lo, so)));
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Empty (⊥ = contradictory constraints — most precise, bottom of lattice). */
    public static PLPolyhedron bottom(int li, int si, int lo, int so) {
        try {
            return new PLPolyhedron(li, si, lo, so,
                    new Abstract1(mgr(), buildEnv(li, si, lo, so), true));
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Constructs a polyhedron from an explicit constraint set; universe ∧ cs. */
    public static PLPolyhedron of(int li, int si, int lo, int so, Lincons1[] cs) {
        try (ApronScope sc = ApronScope.open()) {
            Environment env = buildEnv(li, si, lo, so);
            Abstract1 abs = ApronScope.track(new Abstract1(mgr(), env));
            abs = ApronScope.track(abs.meetCopy(mgr(), cs));
            PLPolyhedron out = new PLPolyhedron(li, si, lo, so, abs);
            sc.closeKeeping(out);
            return out;
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Process-portable snapshot (3-process pre-pass: P1 ships finalised summaries
    // to the fragment builders P2 without their re-running the summary fixpoint)
    // =========================================================================

    /**
     * A process-portable snapshot of a summary relation: its dimension signature plus
     * its constraint set as EXACT rationals, carrying no native Apron backing (so it
     * survives Java serialisation across a process boundary). This is the wire form the
     * summary-pre-pass process ships to a fragment builder, which rebuilds it with
     * {@link PLPolyhedron#fromSerial} and composes against it — avoiding the builder
     * re-running the ~3–4 GB off-heap summary fixpoint. Reconstruction is exact: the
     * rebuilt polyhedron carries the same constraint set, so a composition against it is
     * byte-identical to one against the original (asserted by a round-trip equality test).
     */
    public static final class SerForm implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        final int li, si, lo, so;
        final Con[] cons;
        SerForm(int li, int si, int lo, int so, Con[] cons) {
            this.li = li; this.si = si; this.lo = lo; this.so = so; this.cons = cons;
        }
        /** One linear constraint: {@code kind} (Apron {@link Lincons1#EQ}/{@code SUPEQ}/{@code SUP}),
         *  its per-variable coefficients as exact {@code num/den} decimal strings, and its constant. */
        static final class Con implements java.io.Serializable {
            private static final long serialVersionUID = 1L;
            final int kind;
            final String[] var;
            final String[] num, den;
            final String cstNum, cstDen;
            Con(int kind, String[] var, String[] num, String[] den, String cstNum, String cstDen) {
                this.kind = kind; this.var = var; this.num = num; this.den = den;
                this.cstNum = cstNum; this.cstDen = cstDen;
            }
        }
    }

    /** The exact rational {@code {num, den}} of a scalar constraint coefficient. */
    private static java.math.BigInteger[] rational(Coeff c) {
        if (!(c instanceof Scalar))
            throw new IllegalStateException("non-scalar coefficient in summary constraint: " + c);
        Mpq q = new Mpq();
        ((Scalar) c).toMpq(q, 0);
        return new java.math.BigInteger[]{ q.getNum().bigIntegerValue(), q.getDen().bigIntegerValue() };
    }

    /** Extracts this relation into a {@link SerForm} (exact rationals, no native backing). */
    public SerForm toSerial() {
        Lincons1[] cs = toLincons();
        SerForm.Con[] cons = new SerForm.Con[cs.length];
        for (int i = 0; i < cs.length; i++) {
            Lincons1 lc = cs[i];
            Linterm1[] ts = lc.getLinterms();
            String[] var = new String[ts.length];
            String[] num = new String[ts.length];
            String[] den = new String[ts.length];
            for (int j = 0; j < ts.length; j++) {
                var[j] = ts[j].getVariable().toString();
                java.math.BigInteger[] r = rational(ts[j].getCoefficient());
                num[j] = r[0].toString();
                den[j] = r[1].toString();
            }
            java.math.BigInteger[] k = rational(lc.getCst());
            cons[i] = new SerForm.Con(lc.getKind(), var, num, den, k[0].toString(), k[1].toString());
        }
        return new SerForm(li, si, lo, so, cons);
    }

    /** Rebuilds the relation a {@link #toSerial} snapshot describes: the same dimension
     *  signature meet the same exact-rational constraint set. Byte-identical relation. */
    public static PLPolyhedron fromSerial(SerForm f) {
        try (ApronScope sc = ApronScope.open()) {
            Environment env = buildEnv(f.li, f.si, f.lo, f.so);
            Lincons1[] cs = new Lincons1[f.cons.length];
            for (int i = 0; i < f.cons.length; i++) {
                SerForm.Con con = f.cons[i];
                Linterm1[] ts = new Linterm1[con.var.length];
                for (int j = 0; j < con.var.length; j++) {
                    ts[j] = new Linterm1(con.var[j],
                            new MpqScalar(new java.math.BigInteger(con.num[j]),
                                          new java.math.BigInteger(con.den[j])));
                }
                Linexpr1 e = new Linexpr1(env, ts,
                        new MpqScalar(new java.math.BigInteger(con.cstNum),
                                      new java.math.BigInteger(con.cstDen)));
                cs[i] = new Lincons1(con.kind, e);
            }
            Abstract1 abs = ApronScope.track(new Abstract1(mgr(), env));
            abs = ApronScope.track(abs.meetCopy(mgr(), cs));
            PLPolyhedron out = new PLPolyhedron(f.li, f.si, f.lo, f.so, abs);
            sc.closeKeeping(out);
            return out;
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Synthetic summary for a one-argument (receiver-only), value-returning
     * library method modelled as a <em>destructive read</em> that strictly
     * decreases the receiver's path-length measure: {@code PL_{1,0 → 1,1}} with
     * {@code lo0 ≤ li0 − 1}. The returned value's length ({@code so0}) is left
     * unconstrained (sound over-approximation).
     *
     * <p>This is the standard well-founded model of {@code java.util.Iterator.next()}
     * (and {@code ListIterator.next()}): each call consumes one element, so on a
     * finite collection's iterator {@code next()} can be invoked at most
     * {@code (remaining)} times. We map that "remaining" quantity onto the
     * iterator receiver's otherwise-opaque path-length slot. Since path lengths
     * are non-negative integers and this summary makes the slot strictly
     * decrease, an iterator local threaded through a loop becomes a ranking
     * function on its own — independent of how the {@code hasNext()} guard is
     * encoded. The {@code extend^PL} MSA-out group then carries the decrease onto
     * the caller variable that aliases the iterator (Def 44).
     *
     * <p><b>Soundness assumption (explicit, standard).</b> This is sound exactly
     * when the receiver's iterator is finite — true for every {@code java.util}
     * collection iterator, which is the contract callers rely on. It is the same
     * documented assumption COSTA/AProVE make for library iterators; an
     * adversarial infinite {@code Iterator} (e.g. {@code Stream.iterate(…)
     * .iterator()}) would violate it, so the recogniser ({@code JdkSummaries})
     * confines this summary to the {@code java.util.Iterator}/{@code ListIterator}
     * {@code next()} entry points.
     */
    public static PLPolyhedron strictlyDecreasingReceiver() {
        try {
            Environment env = buildEnv(1, 0, 1, 1);          // li0 ; lo0 ; so0
            // li0 − lo0 − 1 ≥ 0   ⇔   lo0 ≤ li0 − 1
            Linexpr1 e = new Linexpr1(env, new Linterm1[]{
                    new Linterm1(li(0), new MpqScalar(1)),
                    new Linterm1(lo(0), new MpqScalar(-1))},
                    new MpqScalar(-1));
            try (ApronScope sc = ApronScope.open()) {
                Abstract1 base = ApronScope.track(new Abstract1(mgr(), env));
                Abstract1 abs = ApronScope.track(base.meetCopy(mgr(), new Lincons1[]{ new Lincons1(Lincons1.SUPEQ, e) }));
                PLPolyhedron out = new PLPolyhedron(1, 0, 1, 1, abs);
                sc.closeKeeping(out);
                return out;
            }
        } catch (ApronException ex) { throw new RuntimeException(ex); }
    }

    // =========================================================================
    // Lattice operations (Def 35 ordering/join, Def 51 widening)
    // =========================================================================

    /** ⊑: polyhedron inclusion (this ⊑ other). */
    public boolean leq(PLPolyhedron other) {
        try { return abs.isIncluded(mgr(), other.abs); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** ⊔: convex hull (join). */
    public PLPolyhedron join(PLPolyhedron other) {
        try { return new PLPolyhedron(li, si, lo, so, abs.joinCopy(mgr(), other.abs)); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** ⊓: intersection (meet). */
    public PLPolyhedron meet(PLPolyhedron other) {
        try { return new PLPolyhedron(li, si, lo, so, abs.meetCopy(mgr(), other.abs)); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Widening: {@code this ∇ other}, assuming {@code this ⊑ other}.
     * Uses Bagnara et al. 2005 widening (Apron built-in).
     */
    public PLPolyhedron widen(PLPolyhedron other) {
        try { return new PLPolyhedron(li, si, lo, so, abs.widening(mgr(), other.abs)); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Returns {@code true} iff this polyhedron is empty (⊥). */
    public boolean isBottom() {
        try { return abs.isBottom(mgr()); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Returns {@code true} iff this polyhedron is the universe (⊤). */
    public boolean isTop() {
        try { return abs.isTop(mgr()); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Constraint manipulation
    // =========================================================================

    /** Returns a new polyhedron with the given additional constraints (meet). */
    public PLPolyhedron addConstraints(Lincons1[] cs) {
        try { return new PLPolyhedron(li, si, lo, so, abs.meetCopy(mgr(), cs)); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Splits this relation on the integer input-stack disequality {@code si_slot ≠ 0}
     * into its two convex halves {@code [si_slot ≥ 1]} and {@code [si_slot ≤ −1]}.
     * A disequality is non-convex (a union of two half-spaces), so a single
     * path-length polyhedron cannot express it — the current denotation drops it
     * entirely, which loses the exit bound of a {@code while (x != 0)} loop and
     * makes the abstract ITS spuriously non-terminating. Emitting the two halves as
     * separate ITS transitions instead keeps the union <em>exactly</em> {@code x ≠ 0}
     * (sound) and lets the ranking backend rank the two sign-regions independently
     * (the standard transition-invariant / path-sensitivity move). Empty halves are
     * dropped; an empty result means the guard is unsatisfiable here (caller falls
     * back to the unsplit relation, a sound over-approximation).
     */
    public List<PLPolyhedron> splitInputNonZero(int slot) {
        Environment env = abs.getEnvironment();
        // si_slot − 1 ≥ 0   (si_slot ≥ 1)
        Lincons1 ge = new Lincons1(Lincons1.SUPEQ, new Linexpr1(env,
                new Linterm1[]{ new Linterm1(si(slot), new MpqScalar(1)) },
                new MpqScalar(-1)));
        // −si_slot − 1 ≥ 0  (si_slot ≤ −1)
        Lincons1 le = new Lincons1(Lincons1.SUPEQ, new Linexpr1(env,
                new Linterm1[]{ new Linterm1(si(slot), new MpqScalar(-1)) },
                new MpqScalar(-1)));
        return nonEmptyHalves(ge, le);
    }

    /**
     * Splits this relation on the integer input-stack disequality
     * {@code si_hi ≠ si_lo} ({@code if_icmpne}) into its two convex halves
     * {@code [si_hi ≥ si_lo + 1]} and {@code [si_hi ≤ si_lo − 1]}. Same rationale and
     * soundness as {@link #splitInputNonZero}; only sound for integer operands
     * (distinct ints differ by ≥ 1), so the caller must exclude reference compares
     * ({@code if_acmpne}), where two distinct references say nothing about lengths.
     */
    public List<PLPolyhedron> splitInputCmpNe(int hi, int lo) {
        Environment env = abs.getEnvironment();
        // si_hi − si_lo − 1 ≥ 0   (si_hi ≥ si_lo + 1)
        Lincons1 gt = new Lincons1(Lincons1.SUPEQ, new Linexpr1(env,
                new Linterm1[]{ new Linterm1(si(hi), new MpqScalar(1)),
                                new Linterm1(si(lo), new MpqScalar(-1)) },
                new MpqScalar(-1)));
        // −si_hi + si_lo − 1 ≥ 0  (si_hi ≤ si_lo − 1)
        Lincons1 lt = new Lincons1(Lincons1.SUPEQ, new Linexpr1(env,
                new Linterm1[]{ new Linterm1(si(hi), new MpqScalar(-1)),
                                new Linterm1(si(lo), new MpqScalar(1)) },
                new MpqScalar(-1)));
        return nonEmptyHalves(gt, lt);
    }

    /**
     * This ∧ {@code (li_slot ≥ 0)} — restricts the relation to a non-negative input
     * local. Used by the constant-divisor {@code idiv} sign-split: the floor
     * envelope is sound only when the dividend ≥ 0, so the floor region carries this
     * guard on the input local the dividend reads.
     */
    public PLPolyhedron meetInputLocalNonNeg(int slot) {
        Environment env = abs.getEnvironment();
        Lincons1 ge = new Lincons1(Lincons1.SUPEQ, new Linexpr1(env,
                new Linterm1[]{ new Linterm1(li(slot), new MpqScalar(1)) }, new MpqScalar(0)));
        return addConstraints(new Lincons1[]{ge});
    }

    /**
     * This ∧ {@code (li_slot ≤ −1)} — restricts the relation to a strictly-negative
     * input local. The complement region of {@link #meetInputLocalNonNeg}; carries the
     * sound (both-signs) truncation envelope for the negative-dividend case.
     */
    public PLPolyhedron meetInputLocalNeg(int slot) {
        Environment env = abs.getEnvironment();
        Lincons1 le = new Lincons1(Lincons1.SUPEQ, new Linexpr1(env,
                new Linterm1[]{ new Linterm1(li(slot), new MpqScalar(-1)) }, new MpqScalar(-1)));
        return addConstraints(new Lincons1[]{le});
    }

    /** Meets this with each half-space, keeping only the non-empty results. */
    private List<PLPolyhedron> nonEmptyHalves(Lincons1 a, Lincons1 b) {
        List<PLPolyhedron> out = new ArrayList<PLPolyhedron>(2);
        PLPolyhedron ha = addConstraints(new Lincons1[]{a});
        PLPolyhedron hb = addConstraints(new Lincons1[]{b});
        // Keep only the non-empty halves; free an empty half's native backing now (it
        // never escapes) instead of leaving it for the GC's Cleaner.
        if (!ha.isBottom()) out.add(ha); else ha.dispose();
        if (!hb.isBottom()) out.add(hb); else hb.dispose();
        return out;
    }

    /**
     * Tests whether all points in this polyhedron satisfy the given constraint.
     * Useful for unit tests.
     */
    public boolean satisfies(Lincons1 c) {
        try { return abs.satisfy(mgr(), c); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Sequential composition (;^PL, p.33 of TOPLAS 2010)
    // =========================================================================

    /**
     * Sequential composition {@code this ;^PL other}.
     *
     * <p>Requires {@code this.lo == other.li} and {@code this.so == other.si}.
     * The intermediate variables (output of {@code this} = input of {@code other})
     * are renamed to temporaries {@code tl_k} / {@code ts_k}, the two polyhedra
     * are extended to the joint environment, met, and the temporaries are
     * projected out.
     *
     * @return polyhedron over {@code (li, si) → (other.lo, other.so)}
     */
    public PLPolyhedron seqCompose(PLPolyhedron other) {
        if (ABS0_COMPOSE) return seqComposeAbs0(other);
        // Step 1: rename this's output lo_k/so_k → tl_k/ts_k
        String[] thisOutFrom = new String[lo + so];
        String[] thisOutTo   = new String[lo + so];
        for (int k = 0; k < lo; k++) { thisOutFrom[k]    = "lo" + k; thisOutTo[k]    = "tl" + k; }
        for (int k = 0; k < so; k++) { thisOutFrom[lo+k] = "so" + k; thisOutTo[lo+k] = "ts" + k; }

        // Step 2: rename other's input li_k/si_k → tl_k/ts_k
        String[] otherInFrom = new String[other.li + other.si];
        String[] otherInTo   = new String[other.li + other.si];
        for (int k = 0; k < other.li; k++) { otherInFrom[k]         = "li" + k; otherInTo[k]         = "tl" + k; }
        for (int k = 0; k < other.si; k++) { otherInFrom[other.li+k] = "si" + k; otherInTo[other.li+k] = "ts" + k; }

        try {
            // Composition is the hottest path of the whole-program summary fixpoint and
            // every intermediate polyhedron here is a throwaway. The copy-based Apron ops
            // (renameCopy/changeEnvironmentCopy/meetCopy) each allocate a fresh native
            // Abstract0 whose backing is freed only once the JVM GC lets Apron's Cleaner
            // run — at whole-jar scale they accumulate far faster than they are reclaimed,
            // bloating off-heap RSS by gigabytes. So we allocate exactly two owned scratch
            // polyhedra (a1, a2) and drive the rest with Apron's IN-PLACE operations, which
            // free the superseded native representation synchronously in C. Invariant: the
            // shared fields {@code abs}/{@code other.abs} are immutable and MUST NOT be
            // mutated — a1/a2 are always fresh copies (renameCopy, or an explicit copy
            // constructor when no rename is needed) before any in-place op touches them.
            long _t0 = COMPOSE_PROFILE ? System.nanoTime() : 0L;
            Abstract1 a1 = thisOutFrom.length > 0
                    ? abs.renameCopy(mgr(), thisOutFrom, thisOutTo) : new Abstract1(mgr(), abs);
            Abstract1 a2 = otherInFrom.length > 0
                    ? other.abs.renameCopy(mgr(), otherInFrom, otherInTo) : new Abstract1(mgr(), other.abs);
            if (COMPOSE_PROFILE) { PROF_RENAME.addAndGet(System.nanoTime() - _t0); }

            // THIN MEET (-Dbcterm.thinMeet): meet over the *capped* frame, not the full one.
            //
            // The §8 cap forgets every local of index ≥ K (LOCALS_TRACKED) but Apron's forget
            // KEEPS the dimension (sets it ⊤), so a wide-frame method still meets over all its
            // local dims — and the profile shows 93% of meet time is spent on joint envs ≥49
            // dims that are mostly such topped (⊤) locals. Those high dims carry no information:
            // `this` is always a capped fixpoint state (entryRelation and every seqCompose result
            // are capped, so its li≥K / lo≥K are ⊤), and after renaming both operands' high
            // locals (li≥K of a1, the tl≥K shared frame, lo≥K of a2's output) are ⊤ on at least
            // one side. Projecting them out *before* the meet therefore derives exactly the same
            // low-dim consequences as the cap's forget does *after* (forget = project + re-add
            // free; removal here = the same projection), while the meet runs over the small
            // capped joint env instead of the full one. We then re-expand the result to the full
            // (li, other.lo) frame with the high locals as ⊤ — byte-identical to forget-after,
            // but cheap. Guarded by the byte-id corpus harness; falls back to the exact path off.
            final int K = LOCALS_TRACKED;
            final boolean thin = THIN_MEET && K > 0;
            final int jli  = thin ? Math.min(li, K)       : li;        // capped input locals
            final int jlo  = thin ? Math.min(lo, K)       : lo;        // capped tl temporaries (this.lo == other.li)
            final int jolo = thin ? Math.min(other.lo, K) : other.lo;  // capped output locals

            // Build the (full) joint environment {li*, si*, tl*, ts*, lo*, so*}. Its variable set
            // depends only on the six dimension counts, and seqCompose is the hottest path of the
            // whole-program fixpoint — the same few signatures recur millions of times. Constructing
            // one sorts the StringVar names (the dominant Apron leaf in the export profile), so
            // memoise by the packed signature exactly as buildEnv does.
            Environment fullJoint = jointEnv(li, si, lo, so, other.lo, other.so);

            if (DIM_PROBE) {
                int jdim = li + si + lo + so + other.lo + other.so;
                if (jdim > MAX_DIM_SEEN) {
                    MAX_DIM_SEEN = jdim;
                    System.err.println("[dimProbe] new max joint dim = " + MAX_DIM_SEEN
                            + " (li=" + li + " si=" + si + " lo=" + lo + " so=" + so
                            + " other.lo=" + other.lo + " other.so=" + other.so + ")");
                }
            }

            long _t1 = COMPOSE_PROFILE ? System.nanoTime() : 0L;
            // Lift both operands to the joint env as ⊤ (add-only ⇒ project=false; with project=true
            // Apron would set the ADDED dims to 0, not ⊤). Then, in thin mode, PROJECT the high
            // local dims out of both operands (remove-only on the reduced joint ⇒ project=true) so
            // the meet runs over the small capped frame. Projecting a high dim derives exactly the
            // same low-dim consequences the §8 cap's forget would derive after the meet, so the
            // result is the forget-after relation — but the meet never materialises the wide frame.
            a1.changeEnvironment(mgr(), fullJoint, false);  // in-place: lift a1 to joint env (⊤)
            a2.changeEnvironment(mgr(), fullJoint, false);  // in-place: lift a2 to joint env (⊤)
            if (thin && (jli < li || jlo < lo || jolo < other.lo)) {
                Environment redJoint = jointEnv(jli, si, jlo, so, jolo, other.so);
                a1.changeEnvironment(mgr(), redJoint, true);   // project a1's high local dims out
                a2.changeEnvironment(mgr(), redJoint, true);   // project a2's high local dims out
            }
            long _t2 = COMPOSE_PROFILE ? System.nanoTime() : 0L;
            a1.meet(mgr(), a2);                             // in-place: a1 := a1 ⊓ a2 (a2 spent)
            a2.dispose();   // free a2's native polyhedron now (spent) instead of awaiting GC's Cleaner
            if (COMPOSE_PROFILE) {
                long meetNs = System.nanoTime() - _t2;
                PROF_LIFT.addAndGet(_t2 - _t1);
                PROF_MEET.addAndGet(meetNs);
                int band = profBand(jli + si + jlo + so + jolo + other.so);
                PROF_MEET_BY_DIM[band].addAndGet(meetNs);
                PROF_CALLS_BY_DIM[band].incrementAndGet();
            }

            // Optional native-memory pacing inside a single method's summary fixpoint: one
            // heavy method composes thousands of states, each leaving a now-unreachable
            // predecessor whose off-heap backing is freed only when the GC enqueues it for
            // Apron's Cleaner (the on-heap wrappers are tiny, so GC rarely fires on its own).
            // A periodic System.gc() forces that enqueue so the Cleaner keeps pace. Off by
            // default (0); set -Dbcterm.gcEveryComposes=N for whole-jar export.
            if (GC_EVERY_COMPOSES > 0 && (COMPOSES.incrementAndGet() % GC_EVERY_COMPOSES) == 0) System.gc();

            // Project away temporaries by switching to the (capped) result environment (in-place).
            Environment resultEnv = buildEnv(jli, si, jolo, other.so);
            long _t3 = COMPOSE_PROFILE ? System.nanoTime() : 0L;
            a1.changeEnvironment(mgr(), resultEnv, true);
            long _t4 = COMPOSE_PROFILE ? System.nanoTime() : 0L;

            if (thin) {
                // Re-expand to the full (li, other.lo) frame, the high locals re-added as ⊤
                // — exactly the state the cap's forget would have left, but never materialised
                // during the meet. The reduced project above already played the cap's role.
                if (jli < li || jolo < other.lo) {
                    a1.changeEnvironment(mgr(), buildEnv(li, si, other.lo, other.so), false);
                }
            } else {
                // TOPLAS §8 worst-case cap: drop the highest local slots so the relation stays
                // sparse (see LOCALS_TRACKED). seqCompose is the single chokepoint through which
                // every per-method state evolves, so capping here bounds the whole fixpoint.
                capLocalsInPlace(a1, li, other.lo);
            }
            if (COMPOSE_PROFILE) {
                PROF_PROJECT.addAndGet(_t4 - _t3);
                PROF_CAP.addAndGet(System.nanoTime() - _t4);
                PROF_CALLS.incrementAndGet();
            }

            return new PLPolyhedron(li, si, other.lo, other.so, a1);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    // -------------------------------------------------------------------------
    // Abstract0 (integer-dimension) fast path — see ABS0_COMPOSE.
    // -------------------------------------------------------------------------

    /**
     * The full dimension-map program of one {@code this ;^PL other} composition, precomputed from
     * the six dimension counts (and the thin flag) so the millions of compositions that share a
     * shape reuse it. Every {@link Dimperm}/{@link Dimchange} here is the object Apron derives from
     * the (memoised) environments — the same maps {@link #seqCompose}'s Abstract1 ops compute
     * internally — so replaying them at the {@code Abstract0} level in {@link #seqComposeAbs0} is
     * byte-identical to the Abstract1 path while doing zero per-compose name resolution.
     */
    private static final class ComposePlan {
        final Dimperm permThis;        // rename this outputs lo/so → tl/ts (null if none)
        final Dimperm permOther;       // rename other inputs li/si → tl/ts (null if none)
        final Dimchange[] liftThis;    // renamed(this) env → full joint env (add ⊤)
        final Dimchange[] liftOther;   // renamed(other) env → full joint env (add ⊤)
        final boolean thinProject;
        final Dimchange[] thinProj;    // full joint → capped joint (remove high locals), both operands
        final Dimchange[] resultProj;  // meet env → result env (remove temporaries)
        final boolean reexpand;
        final Dimchange[] reexpandDc;  // result env → full frame (re-add high locals as ⊤)
        final int[] capDims;           // non-thin §8 cap: dims to forget in the result env (or null)
        final Environment finalEnv;    // env of the produced value = buildEnv(li, si, other.lo, other.so)
        ComposePlan(Dimperm permThis, Dimperm permOther, Dimchange[] liftThis, Dimchange[] liftOther,
                boolean thinProject, Dimchange[] thinProj, Dimchange[] resultProj,
                boolean reexpand, Dimchange[] reexpandDc, int[] capDims, Environment finalEnv) {
            this.permThis = permThis; this.permOther = permOther;
            this.liftThis = liftThis; this.liftOther = liftOther;
            this.thinProject = thinProject; this.thinProj = thinProj; this.resultProj = resultProj;
            this.reexpand = reexpand; this.reexpandDc = reexpandDc;
            this.capDims = capDims; this.finalEnv = finalEnv;
        }
    }

    private static final java.util.concurrent.ConcurrentHashMap<Long, ComposePlan> PLAN_CACHE =
            new java.util.concurrent.ConcurrentHashMap<Long, ComposePlan>();

    /** Applies one memoised env transform at the Abstract0 level, mirroring {@code changeEnvironment}
     *  (add the new dims — {@code project} sets them to 0 vs ⊤ — then remove the gone dims). */
    private static void applyDc(Manager m, Abstract0 a, Dimchange[] dc, boolean project) throws ApronException {
        if (dc == null) return;
        if (dc[0] != null) a.addDimensions(m, dc[0], project);
        if (dc[1] != null) a.removeDimensions(m, dc[1]);
    }

    /**
     * Abstract0 replay of {@link #seqCompose}: identical native polyhedral operations (permute,
     * add/remove dims, meet, forget) driven by the memoised {@link ComposePlan}, with the result
     * re-attached to its positional names exactly once. See {@link #ABS0_COMPOSE}.
     */
    private PLPolyhedron seqComposeAbs0(PLPolyhedron other) {
        try {
            ComposePlan plan = planFor(other);
            final Manager m = mgr();
            // First op must COPY (abs/other.abs are shared immutable fields, never mutated).
            Abstract0 a1 = plan.permThis != null
                    ? abs.getAbstract0Ref().permuteDimensionsCopy(m, plan.permThis)
                    : new Abstract0(m, abs.getAbstract0Ref());
            Abstract0 a2 = plan.permOther != null
                    ? other.abs.getAbstract0Ref().permuteDimensionsCopy(m, plan.permOther)
                    : new Abstract0(m, other.abs.getAbstract0Ref());
            applyDc(m, a1, plan.liftThis, false);   // lift to joint env as ⊤ (add-only ⇒ project=false)
            applyDc(m, a2, plan.liftOther, false);
            if (plan.thinProject) {                 // project high locals out before the meet (thin)
                applyDc(m, a1, plan.thinProj, true);
                applyDc(m, a2, plan.thinProj, true);
            }
            a1.meet(m, a2);                         // a1 := a1 ⊓ a2
            a2.dispose();                           // free the spent operand now
            if (GC_EVERY_COMPOSES > 0 && (COMPOSES.incrementAndGet() % GC_EVERY_COMPOSES) == 0) System.gc();
            applyDc(m, a1, plan.resultProj, true);  // project temporaries out
            if (plan.reexpand) {
                applyDc(m, a1, plan.reexpandDc, false);   // thin: re-add high locals as ⊤
            } else if (plan.capDims != null) {
                a1.forget(m, plan.capDims, false);        // non-thin: §8 worst-case cap
            }
            Abstract1 out = Abs0Bridge.wrap(m, plan.finalEnv, a1);
            return new PLPolyhedron(li, si, other.lo, other.so, out);
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /** Memoised {@link ComposePlan} for {@code this ;^PL other}, keyed by the six dim counts + thin. */
    private ComposePlan planFor(PLPolyhedron other) throws ApronException {
        final int K = LOCALS_TRACKED;
        final boolean thin = THIN_MEET && K > 0;
        long key = (li & 0x3FFL) | ((si & 0x3FFL) << 10) | ((lo & 0x3FFL) << 20)
                | ((so & 0x3FFL) << 30) | ((long)(other.lo & 0x3FFL) << 40)
                | ((long)(other.so & 0x3FFL) << 50) | ((thin ? 1L : 0L) << 62);
        ComposePlan p = PLAN_CACHE.get(key);
        if (p != null) return p;
        p = buildPlan(li, si, lo, so, other.li, other.si, other.lo, other.so, thin, K);
        PLAN_CACHE.putIfAbsent(key, p);
        return p;
    }

    /** Builds a {@link ComposePlan} by deriving each map through the very {@link Environment} methods
     *  that {@code renameCopy}/{@code changeEnvironment}/{@code forget} call internally, so the replay
     *  is provably the same transformation. {@code oLi==lo} and {@code oSi==so} (seqCompose precondition). */
    private static ComposePlan buildPlan(int li, int si, int lo, int so,
            int oLi, int oSi, int oLo, int oSo, boolean thin, int K) throws ApronException {
        // Rename maps (mirror seqCompose steps 1–2).
        String[] tf = new String[lo + so], tt = new String[lo + so];
        for (int k = 0; k < lo; k++) { tf[k] = "lo" + k; tt[k] = "tl" + k; }
        for (int k = 0; k < so; k++) { tf[lo + k] = "so" + k; tt[lo + k] = "ts" + k; }
        String[] of = new String[oLi + oSi], ot = new String[oLi + oSi];
        for (int k = 0; k < oLi; k++) { of[k] = "li" + k; ot[k] = "tl" + k; }
        for (int k = 0; k < oSi; k++) { of[oLi + k] = "si" + k; ot[oLi + k] = "ts" + k; }

        Dimperm permThis = null; Environment renThisEnv;
        if (tf.length > 0) { Dimperm[] ph = new Dimperm[1]; renThisEnv = buildEnv(li, si, lo, so).rename(tf, tt, ph); permThis = ph[0]; }
        else renThisEnv = buildEnv(li, si, lo, so);
        Dimperm permOther = null; Environment renOtherEnv;
        if (of.length > 0) { Dimperm[] po = new Dimperm[1]; renOtherEnv = buildEnv(oLi, oSi, oLo, oSo).rename(of, ot, po); permOther = po[0]; }
        else renOtherEnv = buildEnv(oLi, oSi, oLo, oSo);

        Environment fullJoint = jointEnv(li, si, lo, so, oLo, oSo);
        Dimchange[] liftThis = renThisEnv.dimchange2(fullJoint);
        Dimchange[] liftOther = renOtherEnv.dimchange2(fullJoint);

        int jli = thin ? Math.min(li, K) : li;
        int jlo = thin ? Math.min(lo, K) : lo;
        int jolo = thin ? Math.min(oLo, K) : oLo;
        boolean thinProject = thin && (jli < li || jlo < lo || jolo < oLo);
        Environment meetEnv = fullJoint;
        Dimchange[] thinProj = null;
        if (thinProject) {
            Environment redJoint = jointEnv(jli, si, jlo, so, jolo, oSo);
            thinProj = fullJoint.dimchange2(redJoint);
            meetEnv = redJoint;
        }

        Environment resultEnv = buildEnv(jli, si, jolo, oSo);
        Dimchange[] resultProj = meetEnv.dimchange2(resultEnv);

        Environment fullFrame = buildEnv(li, si, oLo, oSo);
        boolean reexpand = false; Dimchange[] reexpandDc = null; int[] capDims = null;
        if (thin) {
            if (jli < li || jolo < oLo) { reexpand = true; reexpandDc = resultEnv.dimchange2(fullFrame); }
        } else if (K > 0) {
            // capLocalsInPlace(a1, li, oLo): forget li_k and lo_k for k ≥ K (resultEnv == fullFrame here).
            List<Integer> ds = new ArrayList<Integer>();
            for (int k = K; k < li; k++) ds.add(Integer.valueOf(resultEnv.dimOfVar("li" + k)));
            for (int k = K; k < oLo; k++) ds.add(Integer.valueOf(resultEnv.dimOfVar("lo" + k)));
            if (!ds.isEmpty()) {
                capDims = new int[ds.size()];
                for (int i = 0; i < capDims.length; i++) capDims[i] = ds.get(i).intValue();
            }
        }
        return new ComposePlan(permThis, permOther, liftThis, liftOther,
                thinProject, thinProj, resultProj, reexpand, reexpandDc, capDims, fullFrame);
    }

    // =========================================================================
    // Whole-method summary support (Def 50/51 callee return relation)
    // =========================================================================

    /**
     * Entry relation of a method body: {@code PL_{argc, 0 → n, 0}} with
     * {@code lo_k = li_k} for the {@code argc} parameters and the remaining
     * {@code n - argc} locals left unconstrained (uninitialised, overwritten
     * before use in valid bytecode). The starting point of the forward
     * path-length fixpoint that computes a method's input→return summary.
     */
    public static PLPolyhedron entryRelation(int argc, int n) {
        try {
            Environment env = buildEnv(argc, 0, n, 0);
            List<Lincons1> cs = new ArrayList<Lincons1>();
            for (int k = 0; k < argc && k < n; k++) {
                cs.add(Unchanged.makeEq(env, lo(k), li(k)));
            }
            try (ApronScope sc = ApronScope.open()) {
                Abstract1 base = ApronScope.track(new Abstract1(mgr(), env));
                Abstract1 a = ApronScope.track(base.meetCopy(mgr(), cs.toArray(new Lincons1[0])));
                capLocalsInPlace(a, argc, n);   // TOPLAS §8 worst-case cap (see LOCALS_TRACKED)
                PLPolyhedron out = new PLPolyhedron(argc, 0, n, 0, a);
                sc.closeKeeping(out);
                return out;
            }
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Projects a method-exit state {@code PL_{argc, 0 → n, m}} onto a callee body
     * summary suitable for {@code extend^PL} ({@link fr.univreunion.bcterm.analysis.pathlength.ExtendPL}):
     * keeps all {@code n} output locals {@code lo_*} (so a modified parameter's
     * final length survives) and, for a non-void method, the returned value as
     * {@code so0} ({@code so_retIdx → so0}); the other stack slots are dropped.
     *
     * @param retIdx     output-stack index of the returned value (ignored when void)
     * @param keepReturn whether the method returns a value (keep {@code so0})
     * @return {@code PL_{argc, 0 → n, keepReturn?1:0}}
     */
    public PLPolyhedron projectToBody(int retIdx, boolean keepReturn) {
        try (ApronScope sc = ApronScope.open()) {
            List<String> keep = new ArrayList<String>();
            for (int k = 0; k < li; k++) keep.add("li" + k);
            for (int k = 0; k < lo; k++) keep.add("lo" + k);
            if (keepReturn) keep.add("so" + retIdx);
            Environment ke = new Environment(new String[0], keep.toArray(new String[0]));
            Abstract1 a = ApronScope.track(abs.changeEnvironmentCopy(mgr(), ke, true));
            if (keepReturn && retIdx != 0) {
                a = ApronScope.track(a.renameCopy(mgr(), new String[]{"so" + retIdx}, new String[]{"so0"}));
            }
            Environment renv = buildEnv(li, 0, lo, keepReturn ? 1 : 0);
            Abstract1 r = ApronScope.track(a.changeEnvironmentCopy(mgr(), renv, false));
            PLPolyhedron out = new PLPolyhedron(li, 0, lo, keepReturn ? 1 : 0, r);
            sc.closeKeeping(out);
            return out;
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Projects a state {@code PL_{argc, 0 → n, m}} onto the relation between the
     * method inputs and the returned value's path length: keeps {@code li_*} and
     * {@code so_retIdx}, renames {@code so_retIdx → so0}, drops everything else.
     *
     * @param retIdx output-stack index of the returned value (top of stack)
     * @return {@code PL_{argc, 0 → 0, 1}} ({@code so0} = returned path length)
     */
    public PLPolyhedron projectToReturn(int retIdx) {
        try (ApronScope sc = ApronScope.open()) {
            List<String> keep = new ArrayList<String>();
            for (int k = 0; k < li; k++) keep.add("li" + k);
            keep.add("so" + retIdx);
            Environment ke = new Environment(new String[0], keep.toArray(new String[0]));
            Abstract1 a = ApronScope.track(abs.changeEnvironmentCopy(mgr(), ke, true));
            if (retIdx != 0) {
                a = ApronScope.track(a.renameCopy(mgr(), new String[]{"so" + retIdx}, new String[]{"so0"}));
            }
            Environment renv = buildEnv(li, 0, 0, 1);
            Abstract1 r = ApronScope.track(a.changeEnvironmentCopy(mgr(), renv, false));
            PLPolyhedron out = new PLPolyhedron(li, 0, 0, 1, r);
            sc.closeKeeping(out);
            return out;
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Projects a caller's forward path-length state {@code PL_{argc, 0 → n, m}} onto the
     * <em>callee input precondition</em> at a call site: keeps the {@code count} actual
     * arguments — the top {@code count} output-stack slots {@code so_x … so_{x+count-1}} —
     * renames {@code so_{x+j} → li_j} and drops everything else, yielding
     * {@code PL_{count, 0 → 0, 0}} (a polyhedron over the callee's input locals only).
     *
     * <p>The actuals are pushed receiver-first, so {@code so_x} is the receiver (callee
     * {@code li0}) and {@code so_{x+k}} the {@code k}-th parameter — exactly the
     * {@code S(x+k)} convention the call-target resolver uses. The result is the numeric
     * precondition this single call site imposes on the callee's entry; joining it over
     * every in-program site gives a precondition that holds on every actual entry (the
     * closed-world whole-program assumption — a convex hull, NOT a meet).
     *
     * @param x     output-stack index of the first actual (= stack height before the args)
     * @param count number of actuals (receiver + params, or just params for a static call)
     * @return {@code PL_{count, 0 → 0, 0}} over {@code li_0 … li_{count-1}}; {@code ⊤} when count ≤ 0
     */
    public PLPolyhedron projectActualsOntoInputs(int x, int count) {
        if (count <= 0) return PLPolyhedron.top(0, 0, 0, 0);
        try (ApronScope sc = ApronScope.open()) {
            List<String> keep = new ArrayList<String>();
            for (int j = 0; j < count; j++) keep.add("so" + (x + j));
            Environment ke = new Environment(new String[0], keep.toArray(new String[0]));
            Abstract1 a = ApronScope.track(abs.changeEnvironmentCopy(mgr(), ke, true));
            String[] from = new String[count];
            String[] to = new String[count];
            for (int j = 0; j < count; j++) { from[j] = "so" + (x + j); to[j] = "li" + j; }
            a = ApronScope.track(a.renameCopy(mgr(), from, to));
            Environment renv = buildEnv(count, 0, 0, 0);
            Abstract1 r = ApronScope.track(a.changeEnvironmentCopy(mgr(), renv, false));
            PLPolyhedron out = new PLPolyhedron(count, 0, 0, 0, r);
            sc.closeKeeping(out);
            return out;
        } catch (ApronException e) { throw new RuntimeException(e); }
    }

    // =========================================================================
    // Dimension accessors
    // =========================================================================

    /** Returns the linear constraints of this polyhedron (for CLP(PL) export). */
    public Lincons1[] toLincons() {
        try { return abs.toLincons(mgr()); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    public int getLi() { return li; }
    public int getSi() { return si; }
    public int getLo() { return lo; }
    public int getSo() { return so; }
    public Abstract1 getAbs() { return abs; }
    public Environment getEnvironment() { return abs.getEnvironment(); }

    /**
     * Returns an independent deep copy (fresh native backing). Used where a single
     * value would otherwise be stored into several owners (e.g. two CFG-successor
     * slots): giving each its own copy keeps ownership single, so any owner can be
     * {@link #dispose}d without dangling the others.
     */
    public PLPolyhedron copy() {
        try { return new PLPolyhedron(li, si, lo, so, new Abstract1(mgr(), abs)); }
        catch (ApronException e) { throw new RuntimeException(e); }
    }

    /**
     * Frees this polyhedron's native (off-heap) backing now, synchronously in C,
     * instead of waiting for the GC to enqueue it for Apron's Cleaner. Call only
     * on a polyhedron this code <em>owns</em> and will not use again (a throwaway
     * fixpoint intermediate); never on a value stored in the summary table or a
     * dataflow map. Idempotent. See {@link apron.Abstract0#dispose}.
     */
    public void dispose() { abs.dispose(); }

    /**
     * The per-input bounding box of this relation, as report-facing {@code LI*}/{@code SI*}
     * constraint strings (e.g. {@code ["LI2 - 1 >= 0", "LI2 - 3 <= 0"]} for {@code 1 <= step <=
     * 3}). For each input local {@code li_k} / stack {@code si_k} it reads Apron's interval
     * bound and emits a {@code >= lo} and/or {@code <= hi} atom for each FINITE endpoint,
     * skipping infinite ones. This is a strictly WEAKER (larger) region than the exact hull —
     * the smallest box containing it — so it stays sound as a "bounded by callers" precondition
     * (box ⊇ hull ⊇ actual call sites) while reading one bound per variable rather than a joint
     * affine relation. Computed on the live polyhedron (no retention); the report path only.
     *
     * Iterates this relation's OWN input dimensions ({@code li0..li_{li-1}}, {@code si0..}),
     * which are exactly the variables present in its Apron environment.
     */
    public List<String> inputBox() {
        List<String> out = new ArrayList<String>();
        try {
            for (int k = 0; k < li; k++) boxAtoms(out, li(k), fr.univreunion.bcterm.its.ItsVars.IN_LOC + k);
            for (int k = 0; k < si; k++) boxAtoms(out, si(k), fr.univreunion.bcterm.its.ItsVars.IN_STK + k);
        } catch (ApronException e) { throw new RuntimeException(e); }
        return out;
    }

    /** Appends the finite lower/upper box atoms of Apron variable {@code apronVar} (rendered
     *  over the report name {@code reportVar}) to {@code out}: {@code reportVar - lo >= 0} for a
     *  finite floor, {@code reportVar - hi <= 0} for a finite ceiling. An infinite endpoint (an
     *  unconstrained side) is skipped; a point interval yields the single equality reader
     *  {@code prettifyAffine} already normalises. */
    private void boxAtoms(List<String> out, String apronVar, String reportVar) throws ApronException {
        apron.Interval iv = abs.getBound(mgr(), apronVar);
        Long lo = finiteIntBound(iv.inf, true);
        Long hi = finiteIntBound(iv.sup, false);
        // A point interval where the exact hull pins the variable prints as an equality only
        // when BOTH rounded endpoints coincide on that integer (a genuine li_k = c); otherwise
        // emit the two half-bounds, each weakened outward, so the box strictly contains the hull.
        if (lo != null && hi != null && lo.equals(hi)) { out.add(reportVar + " - " + lo + " = 0"); return; }
        if (lo != null) out.add(reportVar + " - " + lo + " >= 0");
        if (hi != null) out.add(reportVar + " - " + hi + " <= 0");
    }

    /** An interval endpoint as an integer Long when it is finite, else null. A fractional
     *  endpoint is rounded OUTWARD — a lower bound {@code (isLower)} DOWN, an upper bound UP — so
     *  the emitted integer box strictly contains the real (possibly rational) interval, keeping
     *  it a sound over-approximation of the call region. */
    private static Long finiteIntBound(apron.Scalar s, boolean isLower) {
        if (s.isInfty() != 0) return null;
        double[] d = new double[1];
        s.toDouble(d, 0);
        return isLower ? (long) Math.floor(d[0]) : (long) Math.ceil(d[0]);
    }

    // =========================================================================
    // Helpers — variable naming and environment construction
    // =========================================================================

    /** Input local k: {@code "li" + k}. */
    static String li(int k) { return "li" + k; }
    /** Input stack k: {@code "si" + k}. */
    static String si(int k) { return "si" + k; }
    /** Output local k: {@code "lo" + k}. */
    static String lo(int k) { return "lo" + k; }
    /** Output stack k: {@code "so" + k}. */
    static String so(int k) { return "so" + k; }

    /**
     * Cache of dimension-signature → {@link Environment}. An Apron environment is an
     * immutable value object (a sorted set of dimension names) safe to share across
     * every {@link Abstract1} that uses it, and {@link #buildEnv} is called repeatedly
     * with the same {@code (li, si, lo, so)} signatures across the export. Building one
     * sorts the variable names ({@code StringVar.compareTo}) — the dominant Apron leaf
     * in the whole-jar export profile — so memoising by the signature removes both the
     * repeated allocation and the repeated sort. Bounded (few distinct signatures) and
     * keyed on a packed long; concurrent-safe for a future multi-threaded export.
     */
    private static final java.util.concurrent.ConcurrentHashMap<Long, Environment> ENV_CACHE =
            new java.util.concurrent.ConcurrentHashMap<Long, Environment>();

    static Environment buildEnv(int li, int si, int lo, int so) throws ApronException {
        long key = (li & 0xFFFFL) | ((si & 0xFFFFL) << 16)
                | ((lo & 0xFFFFL) << 32) | ((so & 0xFFFFL) << 48);
        Environment cached = ENV_CACHE.get(key);
        if (cached != null) return cached;
        List<String> vars = new ArrayList<String>();
        for (int k = 0; k < li; k++) vars.add("li" + k);
        for (int k = 0; k < si; k++) vars.add("si" + k);
        for (int k = 0; k < lo; k++) vars.add("lo" + k);
        for (int k = 0; k < so; k++) vars.add("so" + k);
        Environment env = new Environment(new String[0], vars.toArray(new String[0]));
        ENV_CACHE.putIfAbsent(key, env);
        return env;
    }

    /**
     * Cache of seqCompose joint-environment signatures → {@link Environment}. The joint
     * environment {@code {li*, si*, tl*, ts*, lo*, so*}} of a composition depends only on
     * the six dimension counts {@code (li, si, lo, so, other.lo, other.so)}; since the same
     * shapes recur throughout the fixpoint, memoising removes the per-compose name allocation
     * and StringVar sort. Separate from {@link #ENV_CACHE} because the joint shape carries
     * the {@code tl*}/{@code ts*} temporaries that a plain {@code (li,si,lo,so)} env never has.
     */
    private static final java.util.concurrent.ConcurrentHashMap<Long, Environment> JOINT_ENV_CACHE =
            new java.util.concurrent.ConcurrentHashMap<Long, Environment>();

    /** Joint environment for {@code this(li,si,lo,so) ;^PL other(lo,so→other.lo,other.so)}, memoised. */
    static Environment jointEnv(int li, int si, int lo, int so, int oLo, int oSo) throws ApronException {
        long key = (li & 0x3FFL) | ((si & 0x3FFL) << 10) | ((lo & 0x3FFL) << 20)
                | ((so & 0x3FFL) << 30) | ((long)(oLo & 0x3FFL) << 40) | ((long)(oSo & 0x3FFL) << 50);
        Environment cached = JOINT_ENV_CACHE.get(key);
        if (cached != null) return cached;
        List<String> jointVars = new ArrayList<String>();
        for (int k = 0; k < li;  k++) jointVars.add("li" + k);
        for (int k = 0; k < si;  k++) jointVars.add("si" + k);
        for (int k = 0; k < lo;  k++) jointVars.add("tl" + k);  // lo == other.li
        for (int k = 0; k < so;  k++) jointVars.add("ts" + k);  // so == other.si
        for (int k = 0; k < oLo; k++) jointVars.add("lo" + k);
        for (int k = 0; k < oSo; k++) jointVars.add("so" + k);
        Environment env = new Environment(new String[0], jointVars.toArray(new String[0]));
        JOINT_ENV_CACHE.putIfAbsent(key, env);
        return env;
    }

    // =========================================================================
    // Object methods
    // =========================================================================

    @Override
    public String toString() {
        try { return abs.toString(mgr()); }
        catch (Exception e) { return abs.toString(); }
    }
}
