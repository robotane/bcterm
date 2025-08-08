package fr.univreunion.bcterm.denotational;

/**
 * An abstract denotation: a function {@code D → D} on an abstract domain.
 *
 * <p>This is the central object in all four papers' denotational treatment of
 * abstract semantics. Per Secci &amp; Spoto SAS 2005 §5 ("we use a
 * denotational semantics, and abstract denotations are mappings over Sh") and
 * Rossignoli &amp; Spoto VMCAI 2006 §6 ("each method is denoted by a partial
 * function from input to output states"), each method body — and, after
 * compilation, each program point — is denoted by such a function.
 *
 * <p>For path-length (Spoto-Mesnard-Payet TOPLAS 2010, Def 37), a denotation
 * is a polyhedron over input/output variables; {@link #apply} contracts the
 * polyhedron with the incoming abstract state and projects onto the output
 * variables.
 *
 * <p>The legacy {@code execute(JVMState)} mutator from the operational
 * pipeline does <strong>not</strong> appear here: denotations are pure
 * functions on the abstract domain, with no concrete state on the side.
 *
 * @param <D> abstract domain carrier
 */
@FunctionalInterface
public interface AbstractDenotation<D> {

    /** Applies this denotation to {@code in}, yielding the abstract output. */
    D apply(D in);
}
