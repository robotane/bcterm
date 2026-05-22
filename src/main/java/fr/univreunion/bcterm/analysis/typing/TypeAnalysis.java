package fr.univreunion.bcterm.analysis.typing;

import java.util.Set;

/**
 * NC_τ membership check (Definition 9, Rossignoli &amp; Spoto VMCAI 2006).
 *
 * A type is in NC_τ when it is structurally guaranteed to never appear as part
 * of a cyclic heap structure: primitive types and String have no self-referential
 * fields, so any variable of such a type is definitely non-cyclic.
 *
 * Unknown types (null) are conservatively treated as possibly cyclic.
 */
public final class TypeAnalysis {

    private static final Set<String> NON_CYCLIC_TYPES = Set.of(
            "int", "boolean", "byte", "char", "short", "long", "float", "double",
            "void",
            "prim",                      // internal sentinel used by GetFieldInstruction
            "String", "java.lang.String"
    );

    /** JVM primitive types — variables of these types are not heap references and cannot alias. */
    private static final Set<String> PRIMITIVE_TYPES = Set.of(
            "int", "boolean", "byte", "char", "short", "long", "float", "double",
            "void",
            "prim"
    );

    private TypeAnalysis() {
    }

    /** Returns true iff typeName is in NC_τ (provably non-cyclic). */
    public static boolean isNonCyclic(String typeName) {
        if (typeName == null) {
            return false;
        }
        return NON_CYCLIC_TYPES.contains(typeName);
    }

    /**
     * Returns true iff variables of types t1 and t2 may point to the same heap object
     * (conservative SV_τ check, Definition 16 of Secci &amp; Spoto SAS 2005).
     *
     * Two variables can never share when either is of a JVM primitive type (primitives
     * are value types, not heap references). Unknown types (null) are conservative: we
     * assume they might share.
     */
    public static boolean canShare(String t1, String t2) {
        return !isPrimitive(t1) && !isPrimitive(t2);
    }

    private static boolean isPrimitive(String typeName) {
        return typeName != null && PRIMITIVE_TYPES.contains(typeName);
    }
}
