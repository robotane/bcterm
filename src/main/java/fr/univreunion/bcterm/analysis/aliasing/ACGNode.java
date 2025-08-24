package fr.univreunion.bcterm.analysis.aliasing;

import fr.univreunion.bcterm.program.TypeEnvironment;

/**
 * Node of an {@link ACG}: one program point in the bytecode CFG.
 *
 * <p>Def 12 of Nikolić &amp; Spoto ICTAC 2012, p.80: "V contains a node
 * [ins] for each bytecode ins in P; V contains nodes [exit@m] and
 * [exception@m] representing the normal and exceptional final states of m;
 * each node contains an abstract element A representing an approximation of
 * the actual aliasing information at that point."
 *
 * <p>The {@link AliasingState} stored here is mutable during chaotic
 * iteration (Def 13); after convergence it holds the final alias information
 * for this program point.
 */
public final class ACGNode {

    private final String id;
    private final TypeEnvironment tau;
    private AliasingState state;

    /**
     * @param id  unique label for this program point (e.g. "method@block3" or "exit@foo")
     * @param tau type environment at this program point (Def 2)
     */
    public ACGNode(String id, TypeEnvironment tau) {
        this.id = id;
        this.tau = tau;
        this.state = null; // null = "not yet reached" sentinel (= ⊥ of ⊑ = universe set)
    }

    /** Unique identifier for this program point. */
    public String getId() { return id; }

    /** Type environment at this point (determines |τ| and variable names). */
    public TypeEnvironment getTau() { return tau; }

    /**
     * Current alias state.  {@code null} means the node has not yet been
     * reached by the chaotic iteration (treated as the bottom of ⊑, i.e.,
     * all possible expressions are aliased — equivalent to starting from
     * the universe set as described in Def 13).
     */
    public AliasingState getState() { return state; }

    /**
     * Sets the alias state.  Called by {@link AliasingAnalysis} during
     * chaotic iteration.
     *
     * @return {@code true} if the state actually changed
     */
    public boolean setState(AliasingState newState) {
        if (state == null || !state.equals(newState)) {
            state = newState;
            return true;
        }
        return false;
    }

    @Override
    public String toString() {
        return "Node[" + id + ", |τ|=" + tau.size() + ", " + state + "]";
    }
}
