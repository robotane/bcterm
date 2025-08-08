package fr.univreunion.bcterm.clp;

import java.util.Arrays;
import java.util.Collections;

import fr.univreunion.bcterm.analysis.pathlength.relation.PathLengthRelation;
import fr.univreunion.bcterm.analysis.pathlength.relation.PlConstraint;
import fr.univreunion.bcterm.analysis.pathlength.relation.PlLinearExpression;
import junit.framework.TestCase;

public class ClpPlClauseTest extends TestCase {

    public void testRendersRelationAsBlockClause() {
        PathLengthRelation relation = new PathLengthRelation(
                Arrays.asList("L0", "L1"),
                Arrays.asList("L0_out", "L1_out", "L2_out"),
                Collections.singletonList(PlConstraint.eq(
                        PlLinearExpression.variable("L0"),
                        PlLinearExpression.variable("L2_out"))));

        ClpPlClause clause = ClpPlClause.step("b1", Arrays.asList("L0", "L1"),
                relation, new ClpPlClause.Atom("b2", Arrays.asList("L0_out", "L1_out", "L2_out")));

        assertEquals("b1(L0, L1) :-\n"
                + "    { L0 = L2_out },\n"
                + "    b2(L0_out, L1_out, L2_out).", clause.toProlog());
    }

    public void testExistentialsStayOutOfPredicateArguments() {
        PathLengthRelation relation = new PathLengthRelation(
                Collections.singletonList("L0"),
                Collections.singletonList("L0_out"),
                Collections.singletonList("T0"),
                Collections.singletonList(PlConstraint.ge(
                        PlLinearExpression.variable("L0"),
                        PlLinearExpression.variable("T0").plusConstant(1))));

        ClpPlClause clause = ClpPlClause.step("b1", Collections.singletonList("L0"),
                relation, new ClpPlClause.Atom("b2", Collections.singletonList("L0_out")));

        assertEquals("b1(L0) :-\n"
                + "    { L0 >= T0 + 1 },\n"
                + "    b2(L0_out).", clause.toProlog());
    }

    public void testRendersTerminalClauseWithConstraints() {
        PathLengthRelation relation = new PathLengthRelation(
                Collections.singletonList("L0"),
                Collections.singletonList("T0"),
                Collections.singletonList(PlConstraint.eq(
                        PlLinearExpression.variable("L0"),
                        PlLinearExpression.zero())));

        ClpPlClause clause = ClpPlClause.fromRelation("b_exit", relation);

        assertEquals("b_exit(L0) :-\n"
                + "    { L0 = 0 }.\n", clause.toProlog());
    }
}
