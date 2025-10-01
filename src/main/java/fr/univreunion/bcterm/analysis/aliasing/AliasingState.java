package fr.univreunion.bcterm.analysis.aliasing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Aliasing state {@code A_τ = ⟨A_0, …, A_{|τ|-1}⟩}.
 *
 * <p>Def 10 of Nikolić &amp; Spoto ICTAC 2012, p.81:
 * <blockquote>
 *   The abstract domain over τ is
 *   {@code A_τ = ⟨(φ(𝔼_τ))^|τ|, ⊑, ⊔, ⊓⟩}
 *   where {@code A¹ ⊑ A²} iff {@code A¹_i ⊇ A²_i} for each i (inverse
 *   set-inclusion), {@code ⊔ = ∩} (join = pairwise intersection, MUST
 *   analysis) and {@code ⊓ = ∪} (meet = pairwise union).
 * </blockquote>
 *
 * <p>Concretization (Def 11): a state {@code σ} belongs to the concretization
 * of {@code A} iff for every {@code 0 ≤ r < |τ|} and every {@code E ∈ A_r},
 * {@code ⟦E⟧σ = ρ(v_r)}.  The analysis is therefore a MUST (definite)
 * aliasing: an expression in {@code A_r} is guaranteed to evaluate to the same
 * value as {@code v_r} in every possible execution reaching this point.
 *
 * <p>Variables are indexed uniformly: locals first {@code l_0,…,l_{i-1}},
 * then stack elements {@code s_0,…,s_{j-1}}, matching Def 2 of the paper.
 * Component {@code r} corresponds to variable {@code v_r} in dom(τ).
 *
 * <p>Backed by an unmodifiable {@code List<Set<AliasExpression>>>}; all
 * mutations return a fresh {@code AliasingState}.
 */
public final class AliasingState {

    private final List<Set<AliasExpression>> components;

    private AliasingState(List<Set<AliasExpression>> components) {
        this.components = Collections.unmodifiableList(components);
    }

    // =========================================================================
    // Factory methods
    // =========================================================================

    /**
     * Creates a state with {@code size} components, each initialised to the
     * empty set (top element in the ⊑ ordering = "no definite aliases").
     * Used as initial state for method-entry nodes (ParamPassing rule #16).
     */
    public static AliasingState empty(int size) {
        List<Set<AliasExpression>> list = new ArrayList<Set<AliasExpression>>(size);
        for (int i = 0; i < size; i++) {
            list.add(Collections.<AliasExpression>emptySet());
        }
        return new AliasingState(list);
    }

    /**
     * Creates a state with {@code size} components, each initialised to
     * {@code universe} — the bottom element of ⊑ ("all expressions definitely
     * aliased"). Used to seed the greatest-fixpoint chaotic iteration
     * (Def 13, starting from "the set of all possible alias expressions").
     */
    public static AliasingState bottom(int size, Set<AliasExpression> universe) {
        List<Set<AliasExpression>> list = new ArrayList<Set<AliasExpression>>(size);
        for (int i = 0; i < size; i++) {
            list.add(new LinkedHashSet<AliasExpression>(universe));
        }
        return new AliasingState(list);
    }

    /** Builds a state from a pre-constructed list of sets (defensive copy). */
    public static AliasingState of(List<Set<AliasExpression>> components) {
        List<Set<AliasExpression>> copy = new ArrayList<Set<AliasExpression>>(components.size());
        for (Set<AliasExpression> s : components) {
            copy.add(new LinkedHashSet<AliasExpression>(s));
        }
        return new AliasingState(copy);
    }

    // =========================================================================
    // Accessors
    // =========================================================================

    /** Number of components (= |τ|). */
    public int size() {
        return components.size();
    }

    /**
     * Returns the alias set {@code A_r} for variable {@code v_r}.
     *
     * @throws IndexOutOfBoundsException if r is out of range
     */
    public Set<AliasExpression> getAliases(int r) {
        return Collections.unmodifiableSet(components.get(r));
    }

    // =========================================================================
    // Lattice operations (Def 10)
    // =========================================================================

    /**
     * Join {@code ⊔ = ∩}: returns a new state where each component is the
     * pairwise intersection.  This is the standard merge operation for a MUST
     * analysis: only expressions that are definitely aliased on EVERY incoming
     * path are retained.
     *
     * <p>Both states must have the same number of components.
     */
    public AliasingState lub(AliasingState other) {
        // Tolerate differing component counts (a local defined on only one path —
        // e.g. an exception variable bound only in a handler). The missing slots are
        // treated as ∅ (no definite alias), which is the correct MUST-join result:
        // a slot undefined on some path cannot be definitely aliased.
        int size = Math.max(components.size(), other.components.size());
        List<Set<AliasExpression>> result = new ArrayList<Set<AliasExpression>>(size);
        for (int r = 0; r < size; r++) {
            Set<AliasExpression> a = r < components.size()
                    ? components.get(r) : java.util.Collections.<AliasExpression>emptySet();
            Set<AliasExpression> b = r < other.components.size()
                    ? other.components.get(r) : java.util.Collections.<AliasExpression>emptySet();
            Set<AliasExpression> inter = new LinkedHashSet<AliasExpression>(a);
            inter.retainAll(b);
            result.add(inter);
        }
        return new AliasingState(result);
    }

    /**
     * Returns {@code true} if this state is ⊑-smaller than or equal to
     * {@code other}, i.e., {@code this ⊑ other} ↔ for all r, {@code A_r ⊇ other.A_r}.
     * Used by the fixpoint check in chaotic iteration.
     */
    public boolean leq(AliasingState other) {
        int size = Math.max(components.size(), other.components.size());
        for (int r = 0; r < size; r++) {
            Set<AliasExpression> a = r < components.size()
                    ? components.get(r) : java.util.Collections.<AliasExpression>emptySet();
            Set<AliasExpression> b = r < other.components.size()
                    ? other.components.get(r) : java.util.Collections.<AliasExpression>emptySet();
            if (!a.containsAll(b)) return false;
        }
        return true;
    }

    // =========================================================================
    // Structural mutations — all return a fresh AliasingState
    // =========================================================================

    /**
     * Returns a new state with component {@code r} replaced by {@code newSet}.
     */
    public AliasingState withAliases(int r, Set<AliasExpression> newSet) {
        List<Set<AliasExpression>> copy = new ArrayList<Set<AliasExpression>>(components);
        copy.set(r, new LinkedHashSet<AliasExpression>(newSet));
        return new AliasingState(copy);
    }

    /**
     * Extends the state with one new component (empty set) at the end.
     * Used when an instruction pushes a value onto the stack.
     */
    public AliasingState extend() {
        List<Set<AliasExpression>> copy = new ArrayList<Set<AliasExpression>>(components);
        copy.add(new LinkedHashSet<AliasExpression>());
        return new AliasingState(copy);
    }

    /**
     * Extends the state with one new component initialised to {@code initialSet}.
     */
    public AliasingState extend(Set<AliasExpression> initialSet) {
        List<Set<AliasExpression>> copy = new ArrayList<Set<AliasExpression>>(components);
        copy.add(new LinkedHashSet<AliasExpression>(initialSet));
        return new AliasingState(copy);
    }

    /**
     * Removes the last component (top of stack).
     * Used when an instruction pops a value from the stack.
     */
    public AliasingState retract() {
        if (components.isEmpty()) throw new IllegalStateException("Cannot retract from empty state");
        return new AliasingState(components.subList(0, components.size() - 1));
    }

    /**
     * Removes components from index {@code from} (inclusive) to the end.
     * Used for popping multiple stack elements at once.
     */
    public AliasingState retractTo(int newSize) {
        return new AliasingState(components.subList(0, newSize));
    }

    // =========================================================================
    // Height truncation (§3 end, p.86)
    // =========================================================================

    /**
     * Returns a new state with all alias expressions exceeding {@link AliasExpression#MAX_HEIGHT}
     * removed from every component.  Called after extending with new expressions.
     */
    public AliasingState truncated() {
        List<Set<AliasExpression>> result = new ArrayList<Set<AliasExpression>>(components.size());
        for (Set<AliasExpression> component : components) {
            Set<AliasExpression> filtered = new LinkedHashSet<AliasExpression>();
            for (AliasExpression e : component) {
                if (e.height() <= AliasExpression.MAX_HEIGHT) filtered.add(e);
            }
            result.add(filtered);
        }
        return new AliasingState(result);
    }

    // =========================================================================
    // Object methods
    // =========================================================================

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof AliasingState)) return false;
        return components.equals(((AliasingState) o).components);
    }

    @Override
    public int hashCode() {
        return components.hashCode();
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("AliasingState[");
        for (int r = 0; r < components.size(); r++) {
            if (r > 0) sb.append(", ");
            sb.append("A_").append(r).append("=").append(components.get(r));
        }
        return sb.append(']').toString();
    }
}
