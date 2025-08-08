package fr.univreunion.bcterm.analysis.pathlength.relation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Relational PL polyhedron fragment for one program fragment.
 *
 * Inputs and outputs are ordered because block predicates use positional
 * arguments. Variables projected by composition are tracked explicitly as
 * existential variables: they remain in constraints, but never in predicate
 * arguments. This matches Definition 44's existential projection and the CLP(PL)
 * encoding where body-only variables are existential.
 */
public final class PathLengthRelation {
    private final List<String> inputVariables;
    private final List<String> outputVariables;
    private final List<String> existentialVariables;
    private final List<PlConstraint> constraints;

    public PathLengthRelation(List<String> inputVariables, List<String> outputVariables,
            List<PlConstraint> constraints) {
        this(inputVariables, outputVariables, Collections.emptyList(), constraints);
    }

    public PathLengthRelation(List<String> inputVariables, List<String> outputVariables,
            List<String> existentialVariables, List<PlConstraint> constraints) {
        this.inputVariables = new ArrayList<>(inputVariables);
        this.outputVariables = new ArrayList<>(outputVariables);
        this.existentialVariables = distinct(existentialVariables);
        this.constraints = clean(constraints);
    }

    public static PathLengthRelation identity(List<String> variables) {
        List<String> outputs = new ArrayList<>();
        List<PlConstraint> constraints = new ArrayList<>();
        for (String variable : variables) {
            String output = variable + "'";
            outputs.add(output);
            constraints.add(PlConstraint.eq(PlLinearExpression.variable(output),
                    PlLinearExpression.variable(variable)));
        }
        return new PathLengthRelation(variables, outputs, constraints);
    }

    public List<String> getInputVariables() {
        return Collections.unmodifiableList(inputVariables);
    }

    public List<String> getOutputVariables() {
        return Collections.unmodifiableList(outputVariables);
    }

    public List<String> getExistentialVariables() {
        return Collections.unmodifiableList(existentialVariables);
    }

    public List<PlConstraint> getConstraints() {
        return Collections.unmodifiableList(constraints);
    }

    public PathLengthRelation withRenamedVariables(Map<String, String> renaming) {
        List<String> inputs = rename(inputVariables, renaming);
        List<String> outputs = rename(outputVariables, renaming);
        List<String> existentials = rename(existentialVariables, renaming);
        List<PlConstraint> renamedConstraints = new ArrayList<>();
        for (PlConstraint constraint : constraints) {
            renamedConstraints.add(constraint.renameVariables(renaming));
        }
        return new PathLengthRelation(inputs, outputs, existentials, renamedConstraints);
    }

    public PathLengthRelation compose(PathLengthRelation next, String intermediatePrefix) {
        if (outputVariables.size() != next.inputVariables.size()) {
            throw new IllegalArgumentException("Cannot compose PL relations with incompatible arities: "
                    + outputVariables.size() + " outputs vs " + next.inputVariables.size() + " inputs");
        }

        Map<String, String> leftRenaming = new LinkedHashMap<>();
        Map<String, String> rightRenaming = new LinkedHashMap<>();
        for (int i = 0; i < outputVariables.size(); i++) {
            String intermediate = intermediatePrefix + i;
            leftRenaming.put(outputVariables.get(i), intermediate);
            rightRenaming.put(next.inputVariables.get(i), intermediate);
        }

        PathLengthRelation left = withRenamedVariables(leftRenaming);
        PathLengthRelation right = next.withRenamedVariables(rightRenaming);

        List<PlConstraint> composed = new ArrayList<>(left.constraints);
        composed.addAll(right.constraints);
        List<String> existentials = new ArrayList<>(left.existentialVariables);
        existentials.addAll(right.existentialVariables);
        for (int i = 0; i < outputVariables.size(); i++) {
            existentials.add(intermediatePrefix + i);
        }
        return new PathLengthRelation(left.inputVariables, right.outputVariables, existentials, composed);
    }

    public PathLengthRelation projectOut(String variable) {
        List<String> inputs = without(inputVariables, variable);
        List<String> outputs = without(outputVariables, variable);
        List<String> existentials = new ArrayList<>(existentialVariables);
        if (mentions(variable) && !existentials.contains(variable)) {
            existentials.add(variable);
        }
        return new PathLengthRelation(inputs, outputs, existentials, constraints);
    }

    public String constraintsToClp() {
        List<String> parts = new ArrayList<>();
        for (PlConstraint constraint : constraints) {
            parts.add(constraint.toClp());
        }
        return String.join(", ", parts);
    }

    private static List<String> rename(List<String> variables, Map<String, String> renaming) {
        List<String> result = new ArrayList<>();
        for (String variable : variables) {
            result.add(renaming.getOrDefault(variable, variable));
        }
        return result;
    }

    private boolean mentions(String variable) {
        for (PlConstraint constraint : constraints) {
            if (constraint.getVariables().contains(variable)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> without(List<String> variables, String removed) {
        List<String> result = new ArrayList<>();
        for (String variable : variables) {
            if (!variable.equals(removed)) {
                result.add(variable);
            }
        }
        return result;
    }

    private static List<String> distinct(List<String> variables) {
        return new ArrayList<>(new LinkedHashSet<>(variables));
    }

    private static List<PlConstraint> clean(List<PlConstraint> constraints) {
        Set<PlConstraint> result = new LinkedHashSet<>();
        for (PlConstraint constraint : constraints) {
            if (!constraint.isTautology()) {
                result.add(constraint);
            }
        }
        return new ArrayList<>(result);
    }
}
