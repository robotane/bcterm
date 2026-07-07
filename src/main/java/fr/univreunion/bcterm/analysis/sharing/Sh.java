package fr.univreunion.bcterm.analysis.sharing;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Sh_τ — one element of the pair-sharing abstract domain.
 *
 * <p>Def 18 of Secci &amp; Spoto SAS 2005, p.9:
 * <blockquote>
 *   Sh_τ = {sh ⊆ SV_τ | if (v1,v2) ∈ sh then (v1,v1) ∈ sh and (v2,v2) ∈ sh}
 * </blockquote>
 * ordered by set inclusion. Reflexive pairs (v,v) ∈ sh mean "v is non-null".
 *
 * <p>Instances are immutable. Every operation that modifies the element returns
 * a new Sh. Callers must call {@link #prune(SVtau)} after operations that can
 * introduce pairs outside SV_τ (field access, renaming across type environments).
 */
public final class Sh {

    private static final Sh EMPTY = new Sh(Collections.<SharingPair>emptySet());

    private final Set<SharingPair> pairs;

    /**
     * Lazily-built symmetric adjacency over the pairs (self-pairs carry no
     * edge), in pair-iteration order. Immutability makes the build idempotent,
     * so the unsynchronised publish is a benign race (same pattern as
     * {@code IntegerTransitionSystem.sourceIndex}). Every reachability query
     * ({@code varsSharingWith}, {@code shares}) previously rebuilt this map
     * from scratch — once per call site query, dominating the whole-jar
     * emit/summary phases. Callers must not mutate the returned map.
     */
    private transient volatile Map<String, List<String>> adjacency;

    /** Lazily-built set of every variable occurring in some pair (self-pairs
     *  included) — the {@code isTracked} membership domain. Same benign-race
     *  caching as {@link #adjacency}. */
    private transient volatile Set<String> tracked;

    Map<String, List<String>> adjacency() {
        Map<String, List<String>> adj = adjacency;
        if (adj == null) {
            adj = new java.util.HashMap<String, List<String>>();
            for (SharingPair p : pairs) {
                if (p.a.equals(p.b)) continue;
                adj.computeIfAbsent(p.a, k -> new ArrayList<String>()).add(p.b);
                adj.computeIfAbsent(p.b, k -> new ArrayList<String>()).add(p.a);
            }
            adjacency = adj;
        }
        return adj;
    }

    boolean tracks(String v) {
        Set<String> t = tracked;
        if (t == null) {
            t = new java.util.HashSet<String>();
            for (SharingPair p : pairs) {
                t.add(p.a);
                t.add(p.b);
            }
            tracked = t;
        }
        return t.contains(v);
    }

    /**
     * Takes ownership of {@code pairs}: the set is wrapped, not copied. Every
     * in-package builder passes a freshly-allocated set that it never mutates
     * afterwards, so the previous defensive copy here was pure churn (the #1
     * whole-jar export hot spot, {@code Sh.<init>}). External callers go through
     * {@link #of(Set)}, which copies at the boundary.
     */
    private Sh(Set<SharingPair> pairs) {
        this.pairs = Collections.unmodifiableSet(pairs);
    }

    // -----------------------------------------------------------------------
    // Constructors
    // -----------------------------------------------------------------------

    public static Sh empty() { return EMPTY; }

    public static Sh of(SharingPair... ps) {
        return new Sh(new LinkedHashSet<SharingPair>(Arrays.asList(ps)));
    }

    /** Copies {@code ps} defensively (public boundary). In-package callers that
     *  already own a fresh set should use {@link #ofOwned(Set)}. */
    public static Sh of(Set<SharingPair> ps) {
        return new Sh(new LinkedHashSet<SharingPair>(ps));
    }

    /** Wraps a freshly-built set without copying; the caller must not retain or
     *  mutate it afterwards. */
    static Sh ofOwned(Set<SharingPair> ps) { return new Sh(ps); }

    public static Sh pair(String v1, String v2) {
        return new Sh(Collections.singleton(new SharingPair(v1, v2)));
    }

    // -----------------------------------------------------------------------
    // Accessors
    // -----------------------------------------------------------------------

    public Set<SharingPair> getPairs() { return pairs; }

    public boolean isEmpty() { return pairs.isEmpty(); }

    public boolean contains(String v1, String v2) {
        return pairs.contains(new SharingPair(v1, v2));
    }

    // -----------------------------------------------------------------------
    // Set operations
    // -----------------------------------------------------------------------

    /** Set union (does NOT prune — caller must prune if SV_τ may be violated). */
    public Sh union(Sh other) {
        if (other.pairs.isEmpty()) return this;
        if (this.pairs.isEmpty()) return other;
        Set<SharingPair> result = new LinkedHashSet<SharingPair>(this.pairs);
        result.addAll(other.pairs);
        return new Sh(result);
    }

    /**
     * Single-pair extension: {@code this ∪ {(a,b)}}. Equivalent to
     * {@code union(Sh.pair(a,b))} but avoids the intermediate singleton {@link Sh}
     * and short-circuits when the pair is already present (the dominant case for
     * self-pairs of repeatedly-seen references).
     */
    public Sh with(String a, String b) {
        SharingPair p = new SharingPair(a, b);
        if (pairs.contains(p)) return this;
        Set<SharingPair> result = new LinkedHashSet<SharingPair>(pairs);
        result.add(p);
        return new Sh(result);
    }

    /**
     * Restriction to V: sh|_V = {(v1,v2) ∈ sh | v1 ∈ V ∧ v2 ∈ V}.
     *
     * <p>Def 26 of Secci &amp; Spoto SAS 2005, p.12.
     */
    public Sh restrict(Set<String> V) {
        Set<SharingPair> result = new LinkedHashSet<SharingPair>();
        for (SharingPair p : pairs) {
            if (V.contains(p.a) && V.contains(p.b)) result.add(p);
        }
        return new Sh(result);
    }

    /**
     * Restriction removing v: sh|_{-v} = {(v1,v2) ∈ sh | v1 ≠ v ∧ v2 ≠ v}.
     *
     * <p>Def 26 of Secci &amp; Spoto SAS 2005, p.12.
     */
    public Sh restrictMinus(String v) {
        Set<SharingPair> result = new LinkedHashSet<SharingPair>();
        for (SharingPair p : pairs) {
            if (!p.a.equals(v) && !p.b.equals(v)) result.add(p);
        }
        return new Sh(result);
    }

    /**
     * Renames variable {@code from} to {@code to} in every pair.
     * Used to implement sh[v↦res] in Figs 3 and 4.
     */
    public Sh renameVar(String from, String to) {
        Set<SharingPair> result = new LinkedHashSet<SharingPair>();
        for (SharingPair p : pairs) {
            String na = p.a.equals(from) ? to : p.a;
            String nb = p.b.equals(from) ? to : p.b;
            result.add(new SharingPair(na, nb));
        }
        return new Sh(result);
    }

    /**
     * Applies a variable renaming map. Variables mapped to {@code null} are
     * removed (their pairs are dropped). Variables absent from the map are
     * kept unchanged.
     */
    public Sh renameVars(Map<String, String> sigma) {
        Set<SharingPair> result = new LinkedHashSet<SharingPair>();
        for (SharingPair p : pairs) {
            String na = sigma.containsKey(p.a) ? sigma.get(p.a) : p.a;
            String nb = sigma.containsKey(p.b) ? sigma.get(p.b) : p.b;
            if (na == null || nb == null) continue;
            result.add(new SharingPair(na, nb));
        }
        return new Sh(result);
    }

    /**
     * Prunes pairs not in SV_τ.
     *
     * <p>Applied after every operation that may introduce pairs outside SV_τ
     * (Def 18 enforces sh ⊆ SV_τ).
     */
    public Sh prune(SVtau sv) {
        Set<SharingPair> result = new LinkedHashSet<SharingPair>();
        for (SharingPair p : pairs) {
            if (sv.contains(p.a, p.b)) result.add(p);
        }
        return new Sh(result);
    }

    /**
     * Star-closure of sh w.r.t. V.
     *
     * <p>Def 27 of Secci &amp; Spoto SAS 2005, p.12:
     * <blockquote>
     *   sh^*_V = sh ∪ ({(v1,v2) | ∃v',v''∈V, (v1,v')∈sh ∧ (v2,v'')∈sh} ∩ SV_τ)
     * </blockquote>
     *
     * <p>One-shot (not iterated): adds every pair (v1,v2) where v1 shares with
     * some member of V and v2 shares with some member of V, provided the pair
     * is in SV_τ.
     */
    public Sh starClosure(Set<String> V, SVtau sv) {
        Set<String> reachable = new LinkedHashSet<String>();
        for (SharingPair p : pairs) {
            if (V.contains(p.a)) reachable.add(p.b);
            if (V.contains(p.b)) reachable.add(p.a);
        }
        if (reachable.isEmpty()) return this;

        List<String> reach = new ArrayList<String>(reachable);
        Set<SharingPair> result = new LinkedHashSet<SharingPair>(pairs);
        for (int i = 0; i < reach.size(); i++) {
            for (int j = i; j < reach.size(); j++) {
                String v1 = reach.get(i), v2 = reach.get(j);
                if (sv.contains(v1, v2)) {
                    result.add(new SharingPair(v1, v2));
                }
            }
        }
        return new Sh(result);
    }

    // -----------------------------------------------------------------------
    // Object overrides
    // -----------------------------------------------------------------------

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof Sh)) return false;
        return this.pairs.equals(((Sh) o).pairs);
    }

    @Override
    public int hashCode() { return pairs.hashCode(); }

    @Override
    public String toString() { return pairs.toString(); }
}
