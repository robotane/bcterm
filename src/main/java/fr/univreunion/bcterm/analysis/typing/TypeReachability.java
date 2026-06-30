package fr.univreunion.bcterm.analysis.typing;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.univreunion.bcterm.program.Program;

/**
 * Whole-program <em>type reachability</em> oracle: can a variable of declared
 * type {@code A} and one of declared type {@code B} ever be bound to
 * overlapping structures? Two variables share only when they reach a common
 * heap location, and a location's concrete class constrains who can reach it:
 * the sharing entry assumption "every pair of parameters may share" is
 * refinable to "…&nbsp;when their types allow them to share" (Rossignoli-Spoto
 * VMCAI 2006; Secci-Spoto SAS 2005). This is what lets a stashed visitor child
 * ({@code Expr}) survive a call that mutates a type-disjoint accumulator
 * ({@code Acc} reaching only itself): Def 44's US/UL survivor sets fire even
 * though the two parameters were not proven disjoint by the calling context.
 *
 * <p>{@code R(T)} = the set of concrete classes an object declared {@code T}
 * may reach: every loaded subtype {@code S ≤ T}, plus, transitively, the
 * declared reference-field targets of each (own and inherited fields).
 * {@code mayShare(A, B)} = {@code R(A) ∩ R(B) ≠ ∅} — aliasing is covered
 * because {@code R} contains the classes themselves, not just their children.
 *
 * <p>Sound degradations to ⊤ (may reach anything):
 * <ul>
 *   <li>an EXTERNAL declared or field type, unless it is a recognised
 *       reference-free leaf ({@code String}, boxed primitives): an unknown
 *       library class may hold references to anything;</li>
 *   <li>an INTERFACE type, loaded or not: its implementors are open-ended
 *       (dynamic proxies, {@code invokedynamic} closures capturing arbitrary
 *       state);</li>
 *   <li>a loaded class whose super chain leaves the loaded world before
 *       {@code java/lang/Object}: the inherited fields are unknown.</li>
 * </ul>
 * Simple-name ambiguity (signatures carry simple names; audit B.1) is resolved
 * by the union over every loaded class with that simple name — a sound
 * over-approximation.
 */
public final class TypeReachability {

    /** ⊤: the type may reach anything (external, interface, unknown). */
    private static final Set<String> TOP = null;

    /** External classes that provably hold no reference to program objects. */
    private static final Set<String> LEAF_EXTERNALS = new HashSet<String>(Arrays.asList(
            "java/lang/String", "java/lang/Integer", "java/lang/Long",
            "java/lang/Short", "java/lang/Byte", "java/lang/Character",
            "java/lang/Boolean", "java/lang/Float", "java/lang/Double"));

    // Weak keys so a test-created Program does not pin its oracle forever;
    // Program does not override equals, so WeakHashMap keys by identity here.
    private static final Map<Program, TypeReachability> CACHE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Program, TypeReachability>());

    /** Loaded class → reachable class set ({@link #TOP} = ⊤). */
    private final Map<String, Set<String>> reach = new LinkedHashMap<String, Set<String>>();
    /** Simple name → loaded internal names (signature types are simple, audit B.1). */
    private final Map<String, List<String>> bySimpleName = new LinkedHashMap<String, List<String>>();
    private final Program program;

    public static TypeReachability of(Program program) {
        return CACHE.computeIfAbsent(program, TypeReachability::new);
    }

    private TypeReachability(Program program) {
        this.program = program;
        for (String cls : program.loadedClassNames()) {
            String simple = cls.substring(cls.lastIndexOf('/') + 1);
            bySimpleName.computeIfAbsent(simple, k -> new ArrayList<String>()).add(cls);
        }
        computeReach();
    }

    /**
     * Whether declared types {@code a} and {@code b} (simple source form, e.g.
     * {@code "Block"} / {@code "String[]"}, as carried by method signatures)
     * allow their values to share. Unknown/⊤ on either side ⇒ {@code true}.
     */
    public boolean mayShare(String a, String b) {
        Set<String> ra = reachOfDeclared(a);
        if (ra == TOP) return true;
        Set<String> rb = reachOfDeclared(b);
        if (rb == TOP) return true;
        for (String c : ra) if (rb.contains(c)) return true;
        return false;
    }

    // -------------------------------------------------------------------------
    // R(T) for a declared (simple-form) type
    // -------------------------------------------------------------------------

    private Set<String> reachOfDeclared(String declared) {
        if (declared == null) return TOP;
        String t = declared.trim();
        // Arrays: the array object itself is a location (tagged per element type)
        // and its elements contribute the element type's reach.
        int dims = 0;
        while (t.endsWith("[]")) { t = t.substring(0, t.length() - 2); dims++; }
        if (isPrimitiveName(t)) {
            // A primitive can't share; a primitive ARRAY is a leaf location.
            if (dims == 0) return java.util.Collections.emptySet();
            return java.util.Collections.singleton("[" + t);
        }
        List<String> candidates = candidatesOf(t);
        if (candidates == null) {
            // External: a leaf shares only with itself; anything else is ⊤.
            String leaf = leafExternal(t);
            if (leaf == null) return TOP;
            return dims == 0 ? java.util.Collections.singleton(leaf)
                    : new LinkedHashSet<String>(Arrays.asList(leaf, "[" + leaf));
        }
        Set<String> out = new LinkedHashSet<String>();
        for (String cand : candidates) {
            for (String s : program.loadedClassNames()) {
                if (!program.isSubtype(s, cand)) continue;
                if (program.isInterfaceClass(s)) return TOP;   // open-ended implementors
                Set<String> r = reach.get(s);
                if (r == TOP) return TOP;
                out.addAll(r);
                if (dims > 0) out.add("[" + s);                // the array location itself
            }
            if (program.isInterfaceClass(cand)) return TOP;
        }
        // A declared loaded type with no loaded concrete subtype can still hold
        // null only — empty reach is correct (never shares).
        return out;
    }

    /** Loaded candidates for a simple or internal name; {@code null} = external. */
    private List<String> candidatesOf(String name) {
        if (program.loadedClassNames().contains(name)) {
            return java.util.Collections.singletonList(name);
        }
        List<String> simple = bySimpleName.get(name);
        return simple == null || simple.isEmpty() ? null : simple;
    }

    private static String leafExternal(String name) {
        if (LEAF_EXTERNALS.contains(name)) return name;
        String simple = name.substring(name.lastIndexOf('/') + 1);
        for (String leaf : LEAF_EXTERNALS) {
            if (leaf.endsWith("/" + simple)) return leaf;
        }
        return null;
    }

    private static boolean isPrimitiveName(String t) {
        switch (t) {
            case "int": case "long": case "short": case "byte": case "char":
            case "boolean": case "float": case "double": case "void":
                return true;
            default:
                return false;
        }
    }

    // -------------------------------------------------------------------------
    // Per-class reach fixpoint
    // -------------------------------------------------------------------------

    private void computeReach() {
        Set<String> loaded = program.loadedClassNames();
        // Direct field targets per class (own + inherited); ⊤ recorded as null.
        Map<String, Set<String>> direct = new LinkedHashMap<String, Set<String>>();
        for (String cls : loaded) {
            direct.put(cls, directTargets(cls, loaded));
        }
        // reach(C) = {C} ∪ ⋃ reach(targets); naive iteration to fixpoint (the
        // loaded-class count is small and ⊤ is absorbing).
        for (String cls : loaded) {
            Set<String> d = direct.get(cls);
            if (d == null) { reach.put(cls, TOP); continue; }
            Set<String> r = new LinkedHashSet<String>();
            r.add(cls);
            reach.put(cls, r);
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String cls : loaded) {
                Set<String> r = reach.get(cls);
                if (r == TOP) continue;
                for (String tgt : direct.get(cls)) {
                    if (tgt.startsWith("[") || !loaded.contains(tgt)) {
                        // array-location tokens and external leaves: terminal
                        if (r.add(tgt)) changed = true;
                        continue;
                    }
                    Set<String> rt = reach.get(tgt);
                    if (rt == TOP) { reach.put(cls, TOP); changed = true; break; }
                    if (r.addAll(rt)) changed = true;
                }
                if (reach.get(cls) == TOP) continue;
            }
        }
    }

    /**
     * The direct reachable-location tokens of {@code cls}: for each declared
     * reference field of the class and its loaded super chain, every loaded
     * subtype of the field's declared type (an interface/external/unknown target
     * degrades the whole class to ⊤ = {@code null}); array fields contribute an
     * array-location token plus their element type's targets.
     */
    private Set<String> directTargets(String cls, Set<String> loaded) {
        Set<String> out = new LinkedHashSet<String>();
        String cur = cls;
        while (cur != null && !"java/lang/Object".equals(cur)) {
            if (!loaded.contains(cur)) return null;   // unknown inherited fields
            List<String> descs = program.refFieldDescsOf(cur);
            if (descs != null) {
                for (String desc : descs) {
                    if (!addFieldTargets(desc, loaded, out)) return null;
                }
            }
            List<String> supers = program.directSupertypesOf(cur);
            cur = supers == null || supers.isEmpty() ? null : supers.get(0);
        }
        return out;
    }

    /** Expands one field descriptor into location tokens; {@code false} = ⊤. */
    private boolean addFieldTargets(String desc, Set<String> loaded, Set<String> out) {
        String d = desc;
        int dims = 0;
        while (d.startsWith("[")) { d = d.substring(1); dims++; }
        if (d.length() <= 1) {                          // primitive (array) field
            if (dims > 0) out.add("[" + d);             // leaf location
            return true;
        }
        if (!d.startsWith("L") || !d.endsWith(";")) return true;   // defensive
        String cls = d.substring(1, d.length() - 1);
        if (!loaded.contains(cls)) {
            String leaf = leafExternal(cls);
            if (leaf == null) return false;             // external non-leaf ⇒ ⊤
            out.add(leaf);
            if (dims > 0) out.add("[" + leaf);
            return true;
        }
        if (program.isInterfaceClass(cls)) return false; // open-ended implementors
        for (String s : loaded) {
            if (!program.isSubtype(s, cls)) continue;
            if (program.isInterfaceClass(s)) return false;
            out.add(s);
            if (dims > 0) out.add("[" + s);
        }
        return true;
    }
}
