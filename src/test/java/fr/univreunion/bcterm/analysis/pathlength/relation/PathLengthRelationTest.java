package fr.univreunion.bcterm.analysis.pathlength.relation;

import java.util.Arrays;
import java.util.Collections;

import junit.framework.TestCase;

public class PathLengthRelationTest extends TestCase {

    public void testFormatsGeneralLinearConstraint() {
        PlLinearExpression left = PlLinearExpression.variable("L0")
                .plus(PlLinearExpression.variable("S1"));
        PlLinearExpression right = PlLinearExpression.variable("T0").plusConstant(1);

        assertEquals("L0 + S1 >= T0 + 1", PlConstraint.ge(left, right).toClp());
    }

    public void testIdentityRelationUsesOutputCopies() {
        PathLengthRelation relation = PathLengthRelation.identity(Arrays.asList("L0", "L1"));

        assertEquals(Arrays.asList("L0", "L1"), relation.getInputVariables());
        assertEquals(Arrays.asList("L0'", "L1'"), relation.getOutputVariables());
        assertEquals("L0' = L0, L1' = L1", relation.constraintsToClp());
    }

    public void testComposeKeepsIntermediateVariables() {
        PathLengthRelation first = new PathLengthRelation(
                Arrays.asList("L0"),
                Arrays.asList("L0_out"),
                Collections.singletonList(PlConstraint.ge(
                        PlLinearExpression.variable("L0"),
                        PlLinearExpression.variable("L0_out").plusConstant(1))));

        PathLengthRelation second = new PathLengthRelation(
                Arrays.asList("X0"),
                Arrays.asList("X0_out"),
                Collections.singletonList(PlConstraint.eq(
                        PlLinearExpression.variable("X0_out"),
                        PlLinearExpression.variable("X0"))));

        PathLengthRelation composed = first.compose(second, "M");

        assertEquals(Arrays.asList("L0"), composed.getInputVariables());
        assertEquals(Arrays.asList("X0_out"), composed.getOutputVariables());
        assertEquals(Arrays.asList("M0"), composed.getExistentialVariables());
        assertEquals("L0 >= M0 + 1, X0_out = M0", composed.constraintsToClp());
    }

    public void testProjectOutMovesInterfaceVariableToExistentialWhenMentioned() {
        PathLengthRelation relation = new PathLengthRelation(
                Arrays.asList("L0", "S0"),
                Arrays.asList("L0_out"),
                Collections.singletonList(PlConstraint.eq(
                        PlLinearExpression.variable("S0"),
                        PlLinearExpression.variable("L0_out"))));

        PathLengthRelation projected = relation.projectOut("S0");

        assertEquals(Arrays.asList("L0"), projected.getInputVariables());
        assertEquals(Arrays.asList("L0_out"), projected.getOutputVariables());
        assertEquals(Arrays.asList("S0"), projected.getExistentialVariables());
        assertEquals("S0 = L0_out", projected.constraintsToClp());
    }

    public void testRenamesExistentialVariables() {
        PathLengthRelation relation = new PathLengthRelation(
                Arrays.asList("L0"),
                Arrays.asList("L0_out"),
                Arrays.asList("Tmp"),
                Collections.singletonList(PlConstraint.eq(
                        PlLinearExpression.variable("Tmp"),
                        PlLinearExpression.variable("L0_out"))));

        java.util.Map<String, String> renaming = new java.util.LinkedHashMap<>();
        renaming.put("Tmp", "T0");
        PathLengthRelation renamed = relation.withRenamedVariables(renaming);

        assertEquals(Arrays.asList("T0"), renamed.getExistentialVariables());
        assertEquals("T0 = L0_out", renamed.constraintsToClp());
    }

    public void testRemovesDuplicateAndTautologicalConstraints() {
        PlConstraint tautology = PlConstraint.eq(
                PlLinearExpression.variable("L0"),
                PlLinearExpression.variable("L0"));
        PlConstraint useful = PlConstraint.nonNegative("L0");

        PathLengthRelation relation = new PathLengthRelation(
                Arrays.asList("L0"),
                Arrays.asList("L0_out"),
                Arrays.asList(tautology, useful, useful));

        assertEquals(1, relation.getConstraints().size());
        assertEquals("L0 >= 0", relation.constraintsToClp());
    }
}
