package fr.univreunion.bcterm.clp;

import java.util.List;
import java.util.ArrayList;
import java.util.Collections;

import fr.univreunion.bcterm.analysis.pathlength.relation.PathLengthRelation;

/**
 * One CLP(PL) clause backed by path-length constraints and predicate atoms.
 */
public final class ClpPlClause {
    private final String headPredicate;
    private final List<String> headArguments;
    private final List<Atom> bodyAtoms;
    private final List<String> constraints;

    public ClpPlClause(String headPredicate, List<String> headArguments,
            List<String> constraints, List<Atom> bodyAtoms) {
        this.headPredicate = headPredicate;
        this.headArguments = new ArrayList<>(headArguments);
        this.constraints = new ArrayList<>(constraints);
        this.bodyAtoms = new ArrayList<>(bodyAtoms);
    }

    public static ClpPlClause fromRelation(String headPredicate, PathLengthRelation relation) {
        return new ClpPlClause(headPredicate,
                relation.getInputVariables(),
                relation.getConstraints().isEmpty()
                        ? Collections.<String>emptyList()
                        : Collections.singletonList(relation.constraintsToClp()),
                Collections.emptyList());
    }

    public static ClpPlClause step(String headPredicate, List<String> headArguments,
            PathLengthRelation relation, Atom bodyAtom) {
        return new ClpPlClause(headPredicate, headArguments,
                relation.getConstraints().isEmpty()
                        ? Collections.<String>emptyList()
                        : Collections.singletonList(relation.constraintsToClp()),
                Collections.singletonList(bodyAtom));
    }

    public String toProlog() {
        StringBuilder builder = new StringBuilder();
        builder.append(headPredicate)
                .append("(")
                .append(join(headArguments))
                .append(") :-\n");
        boolean needsComma = !bodyAtoms.isEmpty();
        if (!constraints.isEmpty()) {
            builder.append("    { ")
                    .append(String.join(", ", constraints))
                    .append(" }");
            if (needsComma) {
                builder.append(",");
            } else {
                builder.append(".");
            }
            builder.append("\n");
        }
        if (!bodyAtoms.isEmpty()) {
            for (int i = 0; i < bodyAtoms.size(); i++) {
                if (i > 0) {
                    builder.append(",\n");
                }
                builder.append("    ").append(bodyAtoms.get(i).toProlog());
            }
            builder.append(".");
        } else if (constraints.isEmpty()) {
            builder.append("    true.");
        }
        return builder.toString();
    }

    public static final class Atom {
        private final String predicate;
        private final List<String> arguments;

        public Atom(String predicate, List<String> arguments) {
            this.predicate = predicate;
            this.arguments = new ArrayList<>(arguments);
        }

        public String toProlog() {
            return predicate + "(" + join(arguments) + ")";
        }
    }

    private static String join(List<String> variables) {
        return String.join(", ", variables);
    }
}
