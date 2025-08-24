package fr.univreunion.bcterm.analysis.cyclicity;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Def 11 of Rossignoli &amp; Spoto VMCAI 2006, p.101.
 *
 * <p>An element {@code nc} of the abstract domain:
 * <blockquote>
 *   NC_τ = {nc ∈ ℘(dom(τ)) | NC_τ ⊆ nc}
 * </blockquote>
 * ordered by inverse set-inclusion (⊥ = dom(τ), ⊔ = ∩).
 *
 * <p>Each element nc represents the set of variables proven non-cyclic at a
 * given program point. It always contains NC_τ (variables of non-cyclical
 * static type), which is enforced by the denotations of §6, not here.
 * Instances are immutable; every mutation returns a new NC.
 */
public final class NC {

    private static final NC EMPTY = new NC(Collections.<String>emptySet());

    private final Set<String> vars;

    private NC(Set<String> vars) {
        this.vars = Collections.unmodifiableSet(new LinkedHashSet<String>(vars));
    }

    // -----------------------------------------------------------------------
    // Constructors
    // -----------------------------------------------------------------------

    public static NC empty() { return EMPTY; }

    public static NC of(String... vs) {
        return new NC(new LinkedHashSet<String>(Arrays.asList(vs)));
    }

    public static NC of(Set<String> vs) { return new NC(vs); }

    // -----------------------------------------------------------------------
    // Accessors
    // -----------------------------------------------------------------------

    public Set<String> getVars() { return vars; }

    public boolean contains(String v) { return vars.contains(v); }

    public boolean isEmpty() { return vars.isEmpty(); }

    // -----------------------------------------------------------------------
    // Set operations
    // -----------------------------------------------------------------------

    /** nc ∪ {v} */
    public NC withVar(String v) {
        Set<String> result = new LinkedHashSet<String>(vars);
        result.add(v);
        return new NC(result);
    }

    /** nc ∪ V */
    public NC withVars(Set<String> vs) {
        Set<String> result = new LinkedHashSet<String>(vars);
        result.addAll(vs);
        return new NC(result);
    }

    /** nc \ {v} */
    public NC withoutVar(String v) {
        Set<String> result = new LinkedHashSet<String>(vars);
        result.remove(v);
        return new NC(result);
    }

    /** nc \ V */
    public NC withoutAll(Set<String> vs) {
        Set<String> result = new LinkedHashSet<String>(vars);
        result.removeAll(vs);
        return new NC(result);
    }

    /**
     * nc ∩ other — the join operation (⊔ = ∩ under ⊇ ordering).
     *
     * <p>Def 11, Rossignoli &amp; Spoto VMCAI 2006: the join of two NC elements
     * keeps only what both branches agree to be non-cyclic.
     */
    public NC intersect(NC other) {
        Set<String> result = new LinkedHashSet<String>(vars);
        result.retainAll(other.vars);
        return new NC(result);
    }

    /** nc ∩ V (restriction to a set of variable names) */
    public NC intersect(Set<String> V) {
        Set<String> result = new LinkedHashSet<String>(vars);
        result.retainAll(V);
        return new NC(result);
    }

    /** nc ∪ other */
    public NC union(NC other) {
        Set<String> result = new LinkedHashSet<String>(vars);
        result.addAll(other.vars);
        return new NC(result);
    }

    /** nc[from↦to]: replace variable name {@code from} with {@code to}. */
    public NC renameVar(String from, String to) {
        if (!vars.contains(from)) return this;
        Set<String> result = new LinkedHashSet<String>(vars);
        result.remove(from);
        result.add(to);
        return new NC(result);
    }

    // -----------------------------------------------------------------------
    // Object overrides
    // -----------------------------------------------------------------------

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof NC)) return false;
        return vars.equals(((NC) o).vars);
    }

    @Override
    public int hashCode() { return vars.hashCode(); }

    @Override
    public String toString() { return vars.toString(); }
}
