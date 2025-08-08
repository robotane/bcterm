package fr.univreunion.bcterm.program;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Subtype hierarchy and reference-field types for a set of classes.
 *
 * <p>Used by SVtau (Def 16 of Secci &amp; Spoto SAS 2005) to compute the
 * reachable-classes set C_τ(v). Only reference-typed fields participate;
 * primitives are irrelevant to sharing.
 */
public final class ClassHierarchy {

    /** child → direct superclass name; null entry means the class has no declared parent. */
    private final Map<String, String> parentOf;

    /** class → {fieldName → fieldType}, reference fields only. */
    private final Map<String, Map<String, String>> refFieldsOf;

    /** κ → ↓κ = {κ' | κ' ≤ κ} (reflexive, transitive downward closure). */
    private final Map<String, Set<String>> downwardClosure;

    private ClassHierarchy(Map<String, String> parentOf,
                           Map<String, Map<String, String>> refFieldsOf) {
        this.parentOf = Collections.unmodifiableMap(new LinkedHashMap<>(parentOf));
        Map<String, Map<String, String>> fieldsView = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, String>> e : refFieldsOf.entrySet()) {
            fieldsView.put(e.getKey(), Collections.unmodifiableMap(new LinkedHashMap<>(e.getValue())));
        }
        this.refFieldsOf = Collections.unmodifiableMap(fieldsView);
        this.downwardClosure = buildDownwardClosure(parentOf);
    }

    private static Map<String, Set<String>> buildDownwardClosure(Map<String, String> parentOf) {
        Map<String, Set<String>> dc = new LinkedHashMap<>();
        for (String klass : parentOf.keySet()) {
            dc.computeIfAbsent(klass, k -> new LinkedHashSet<String>()).add(klass);
        }
        for (String child : parentOf.keySet()) {
            String ancestor = parentOf.get(child);
            while (ancestor != null) {
                dc.computeIfAbsent(ancestor, k -> new LinkedHashSet<String>()).add(child);
                ancestor = parentOf.get(ancestor);
            }
        }
        return dc;
    }

    /**
     * ↓κ = {κ' ∈ K | κ' ≤ κ}, i.e. κ and all its subclasses (Def 16,
     * Secci &amp; Spoto SAS 2005 p.9).
     */
    public Set<String> subtypes(String klass) {
        Set<String> s = downwardClosure.get(klass);
        if (s == null) {
            Set<String> self = new LinkedHashSet<String>();
            self.add(klass);
            return Collections.unmodifiableSet(self);
        }
        return Collections.unmodifiableSet(s);
    }

    /** rng(F(κ)) restricted to reference-typed fields. */
    public Set<String> refFieldTypes(String klass) {
        Map<String, String> fields = refFieldsOf.get(klass);
        if (fields == null) return Collections.emptySet();
        return Collections.unmodifiableSet(new LinkedHashSet<String>(fields.values()));
    }

    /**
     * C_τ(v) — all classes reachable from variables of the given declared type,
     * via field reachability.
     *
     * <p>Def 16 of Secci &amp; Spoto SAS 2005, p.9:
     * C_τ^0(v) = ↓τ(v); C_τ^{i+1}(v) = ↓(∪{rng(F(κ)) | κ ∈ C_τ^i(v)}).
     * C_τ(v) = ∪{C_τ^i(v) | i ≥ 0}.
     */
    public Set<String> reachableClasses(String type) {
        if (type == null) return Collections.emptySet();
        Set<String> reached = new LinkedHashSet<String>(subtypes(type));
        Set<String> frontier = new LinkedHashSet<String>(reached);
        while (!frontier.isEmpty()) {
            Set<String> next = new LinkedHashSet<String>();
            for (String klass : frontier) {
                for (String fieldType : refFieldTypes(klass)) {
                    for (String sub : subtypes(fieldType)) {
                        if (reached.add(sub)) {
                            next.add(sub);
                        }
                    }
                }
            }
            frontier = next;
        }
        return Collections.unmodifiableSet(reached);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final Map<String, String> parentOf = new LinkedHashMap<String, String>();
        private final Map<String, Map<String, String>> refFieldsOf = new LinkedHashMap<String, Map<String, String>>();

        /** Declares class {@code name} with direct superclass {@code superClass} (null = root). */
        public Builder addClass(String name, String superClass) {
            parentOf.put(name, superClass);
            return this;
        }

        /** Declares a reference-typed field (primitive fields are omitted). */
        public Builder addRefField(String className, String fieldName, String fieldType) {
            refFieldsOf.computeIfAbsent(className, k -> new LinkedHashMap<String, String>())
                       .put(fieldName, fieldType);
            return this;
        }

        public ClassHierarchy build() {
            return new ClassHierarchy(parentOf, refFieldsOf);
        }
    }
}
