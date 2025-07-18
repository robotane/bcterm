package fr.univreunion.bcterm.analysis.pathlength.relation;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One linear PL constraint suitable for CLP(PL) emission.
 */
public final class PlConstraint {
    public enum Operator {
        LE("<="),
        GE(">="),
        EQ("=");

        private final String symbol;

        Operator(String symbol) {
            this.symbol = symbol;
        }

        public String getSymbol() {
            return symbol;
        }
    }

    private final PlLinearExpression left;
    private final Operator operator;
    private final PlLinearExpression right;

    private PlConstraint(PlLinearExpression left, Operator operator, PlLinearExpression right) {
        this.left = left;
        this.operator = operator;
        this.right = right;
    }

    public static PlConstraint le(PlLinearExpression left, PlLinearExpression right) {
        return new PlConstraint(left, Operator.LE, right);
    }

    public static PlConstraint ge(PlLinearExpression left, PlLinearExpression right) {
        return new PlConstraint(left, Operator.GE, right);
    }

    public static PlConstraint eq(PlLinearExpression left, PlLinearExpression right) {
        return new PlConstraint(left, Operator.EQ, right);
    }

    public static PlConstraint nonNegative(String variable) {
        return ge(PlLinearExpression.variable(variable), PlLinearExpression.zero());
    }

    public PlConstraint renameVariables(Map<String, String> renaming) {
        return new PlConstraint(left.renameVariables(renaming), operator, right.renameVariables(renaming));
    }

    public Set<String> getVariables() {
        Set<String> variables = new java.util.LinkedHashSet<>(left.getVariables());
        variables.addAll(right.getVariables());
        return variables;
    }

    public boolean isTautology() {
        return operator == Operator.EQ && left.equals(right);
    }

    public String toClp() {
        return left.toClp() + " " + operator.getSymbol() + " " + right.toClp();
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof PlConstraint)) {
            return false;
        }
        PlConstraint other = (PlConstraint) obj;
        return left.equals(other.left) && operator == other.operator && right.equals(other.right);
    }

    @Override
    public int hashCode() {
        return Objects.hash(left, operator, right);
    }

    @Override
    public String toString() {
        return toClp();
    }
}
