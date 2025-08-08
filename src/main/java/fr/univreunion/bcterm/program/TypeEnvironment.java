package fr.univreunion.bcterm.program;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Type environment at one bytecode program point.
 *
 * <p>Def 2 of Nikolić &amp; Spoto, ICTAC 2012, p.77 ("Definite Expression
 * Aliasing Analysis for Java Bytecode"):
 * <blockquote>
 *   Let V be the set of variables from L = {l_0, …, l_{i-1}} (i local
 *   variables) and S = {s_0, …, s_{j-1}} (j stack elements). A type
 *   environment is a function τ : V → T, and its domain is written as
 *   dom(τ). The set of type environments is written as 𝒯.
 * </blockquote>
 *
 * <p>Locals and stack slots are addressed uniformly as variables. Variable
 * names follow the paper's convention: {@code l<i>} for the local at slot
 * {@code i}, {@code s<j>} for the stack element at depth {@code j}. The same
 * convention is used by the path-length paper (Spoto-Mesnard-Payet TOPLAS
 * 2010, Def 1, p.10).
 *
 * <p>A {@code TypeEnvironment} is immutable. Bytecode instructions and
 * analyses derive new environments via {@link #with(String, String)} rather
 * than mutating an existing one.
 */
public final class TypeEnvironment {

    private final int locals;
    private final int stack;
    private final Map<String, String> typeOf;

    private TypeEnvironment(int locals, int stack, Map<String, String> typeOf) {
        this.locals = locals;
        this.stack = stack;
        this.typeOf = Collections.unmodifiableMap(typeOf);
    }

    /**
     * Builds a type environment with {@code locals} local slots and
     * {@code stack} stack slots.
     */
    public static TypeEnvironment of(int locals, int stack, Map<String, String> typeOf) {
        return new TypeEnvironment(locals, stack, new LinkedHashMap<>(typeOf));
    }

    /** Empty environment (no variables in scope). */
    public static TypeEnvironment empty() {
        return new TypeEnvironment(0, 0, new LinkedHashMap<>());
    }

    /** Number of local variables {@code l_0, …, l_{locals-1}}. */
    public int locals() {
        return locals;
    }

    /** Number of stack elements {@code s_0, …, s_{stack-1}}. */
    public int stack() {
        return stack;
    }

    /** Total variable count {@code |τ| = locals + stack} (Def 2). */
    public int size() {
        return locals + stack;
    }

    /**
     * Type of variable {@code v} in this environment, or {@code null} if
     * {@code v} is not in {@code dom(τ)}.
     */
    public String typeOf(String variable) {
        return typeOf.get(variable);
    }

    /** Iterable view of {@code dom(τ)}. */
    public Iterable<String> domain() {
        return typeOf.keySet();
    }

    /** Returns a new environment that maps {@code variable} to {@code type}. */
    public TypeEnvironment with(String variable, String type) {
        Map<String, String> updated = new LinkedHashMap<>(typeOf);
        updated.put(variable, type);
        return new TypeEnvironment(locals, stack, updated);
    }
}
