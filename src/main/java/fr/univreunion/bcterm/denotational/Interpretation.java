package fr.univreunion.bcterm.denotational;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An interpretation: an assignment of one abstract denotation to each method
 * of the program.
 *
 * <p>Def 9 of Secci &amp; Spoto SAS 2005, p.8:
 * <blockquote>
 *   An interpretation I maps methods to partial functions on states, such
 *   that I(κ.m) : Σ_{input(κ.m)} → Σ_{output(κ.m)} for each method κ.m.
 * </blockquote>
 *
 * <p>Def 5 of Rossignoli &amp; Spoto VMCAI 2006 carries the same notion to
 * non-cyclicity, and TOPLAS 2010 uses it analogously for path-length.
 *
 * <p>An {@code Interpretation} is the fixpoint variable: the bottom
 * interpretation maps every method to {@link DenotationalDomain#bottom},
 * subsequent interpretations strictly refine it under ⊑, until
 * {@link InterpretationFixpoint} reports stability.
 *
 * @param <D> abstract domain carrier
 */
public final class Interpretation<D> {

    private final Map<String, AbstractDenotation<D>> table;

    private Interpretation(Map<String, AbstractDenotation<D>> table) {
        this.table = Collections.unmodifiableMap(table);
    }

    /** Builds an interpretation from a method-name → denotation map. */
    public static <D> Interpretation<D> of(Map<String, AbstractDenotation<D>> table) {
        return new Interpretation<>(new LinkedHashMap<>(table));
    }

    /** Empty interpretation (no methods bound — distinct from a bottom interpretation). */
    public static <D> Interpretation<D> empty() {
        return new Interpretation<>(new LinkedHashMap<>());
    }

    /** Denotation associated with {@code methodSignature}, or {@code null} if absent. */
    public AbstractDenotation<D> of(String methodSignature) {
        return table.get(methodSignature);
    }

    /** Iterable view of bound method signatures. */
    public Iterable<String> methods() {
        return table.keySet();
    }
}
