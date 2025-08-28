package fr.univreunion.bcterm.clp;

import java.util.List;

/**
 * A single CLP(PL) clause emitted by {@link ClpPlExporter}.
 *
 * <p>Def 53 of Spoto-Mesnard-Payet TOPLAS 2010, p.43. Each clause has the
 * form {@code H :- C, B_1, …, B_k} where {@code C} is a conjunction of
 * linear constraints over path-length variables and the {@code B_i} are
 * calls to block predicates. Both the constraint block and the body are
 * optional (absent constraint block = no {…}; absent body = fact).
 */
public final class ClpPlClause {

    private final String headFunctor;
    private final List<String> headArgs;
    private final List<String> constraints;
    private final List<String> bodyAtoms;

    /**
     * @param headFunctor predicate name (e.g. {@code "b_expand_2"})
     * @param headArgs    head argument names (e.g. {@code ["L0","L1","L2"]})
     * @param constraints linear constraints for the {@code { … }} block
     * @param bodyAtoms   body predicate calls as ready-to-emit strings
     */
    public ClpPlClause(String headFunctor, List<String> headArgs,
                       List<String> constraints, List<String> bodyAtoms) {
        this.headFunctor  = headFunctor;
        this.headArgs     = headArgs;
        this.constraints  = constraints;
        this.bodyAtoms    = bodyAtoms;
    }

    public String getHeadFunctor()    { return headFunctor; }
    public List<String> getHeadArgs() { return headArgs; }

    /** Emits Prolog source for this clause. */
    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(headFunctor).append('(');
        for (int i = 0; i < headArgs.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(headArgs.get(i));
        }
        sb.append(')');

        boolean hasConstraints = constraints != null && !constraints.isEmpty();
        boolean hasBody        = bodyAtoms   != null && !bodyAtoms.isEmpty();

        if (!hasConstraints && !hasBody) {
            sb.append('.');
            return sb.toString();
        }

        sb.append(" :-");

        if (hasConstraints) {
            sb.append("\n    cti:{ ");
            for (int i = 0; i < constraints.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(constraints.get(i));
            }
            sb.append(" }");
            if (hasBody) sb.append(',');
        }

        if (hasBody) {
            for (int i = 0; i < bodyAtoms.size(); i++) {
                sb.append("\n    ").append(bodyAtoms.get(i));
                if (i < bodyAtoms.size() - 1) sb.append(',');
            }
        }

        sb.append('.');
        return sb.toString();
    }
}
