package fr.univreunion.bcterm.analysis.typing;

import java.util.Set;

/**
 * NC_τ membership check (Definition 9, Rossignoli & Spoto VMCAI 2006).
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

    private TypeAnalysis() {
    }

    /** Returns true iff typeName is in NC_τ (provably non-cyclic). */
    public static boolean isNonCyclic(String typeName) {
        if (typeName == null) {
            return false;
        }
        return NON_CYCLIC_TYPES.contains(typeName);
    }
}
