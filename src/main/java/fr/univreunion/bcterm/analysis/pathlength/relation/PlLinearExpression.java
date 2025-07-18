package fr.univreunion.bcterm.analysis.pathlength.relation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Linear expression over path-length variables.
 *
 * The TOPLAS path-length domain is a polyhedral domain, not only a DBM. This
 * class is intentionally general enough for constraints such as x + y >= z.
 */
public final class PlLinearExpression {
    private final LinkedHashMap<String, Integer> coefficients;
    private final int constant;

    private PlLinearExpression(Map<String, Integer> coefficients, int constant) {
        this.coefficients = normalize(coefficients);
        this.constant = constant;
    }

    public static PlLinearExpression zero() {
        return constant(0);
    }

    public static PlLinearExpression constant(int value) {
        return new PlLinearExpression(Collections.emptyMap(), value);
    }

    public static PlLinearExpression variable(String variable) {
        LinkedHashMap<String, Integer> coefficients = new LinkedHashMap<>();
        coefficients.put(variable, 1);
        return new PlLinearExpression(coefficients, 0);
    }

    public PlLinearExpression plus(PlLinearExpression other) {
        LinkedHashMap<String, Integer> result = new LinkedHashMap<>(coefficients);
        for (Map.Entry<String, Integer> entry : other.coefficients.entrySet()) {
            result.put(entry.getKey(), result.getOrDefault(entry.getKey(), 0) + entry.getValue());
        }
        return new PlLinearExpression(result, constant + other.constant);
    }

    public PlLinearExpression minus(PlLinearExpression other) {
        return plus(other.times(-1));
    }

    public PlLinearExpression plusConstant(int value) {
        return new PlLinearExpression(coefficients, constant + value);
    }

    public PlLinearExpression times(int factor) {
        LinkedHashMap<String, Integer> result = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : coefficients.entrySet()) {
            result.put(entry.getKey(), entry.getValue() * factor);
        }
        return new PlLinearExpression(result, constant * factor);
    }

    public PlLinearExpression renameVariables(Map<String, String> renaming) {
        LinkedHashMap<String, Integer> result = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : coefficients.entrySet()) {
            String renamed = renaming.getOrDefault(entry.getKey(), entry.getKey());
            result.put(renamed, result.getOrDefault(renamed, 0) + entry.getValue());
        }
        return new PlLinearExpression(result, constant);
    }

    public Set<String> getVariables() {
        return Collections.unmodifiableSet(coefficients.keySet());
    }

    public boolean isZero() {
        return coefficients.isEmpty() && constant == 0;
    }

    public String toClp() {
        if (coefficients.isEmpty()) {
            return Integer.toString(constant);
        }

        StringBuilder builder = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, Integer> entry : coefficients.entrySet()) {
            int coefficient = entry.getValue();
            if (coefficient == 0) {
                continue;
            }

            if (!first) {
                builder.append(coefficient < 0 ? " - " : " + ");
            } else if (coefficient < 0) {
                builder.append("-");
            }

            int abs = Math.abs(coefficient);
            if (abs != 1) {
                builder.append(abs).append("*");
            }
            builder.append(entry.getKey());
            first = false;
        }

        if (constant != 0) {
            if (constant > 0) {
                builder.append(" + ").append(constant);
            } else {
                builder.append(" - ").append(Math.abs(constant));
            }
        }

        return builder.toString();
    }

    private static LinkedHashMap<String, Integer> normalize(Map<String, Integer> coefficients) {
        LinkedHashMap<String, Integer> result = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : coefficients.entrySet()) {
            if (entry.getValue() != 0) {
                result.put(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof PlLinearExpression)) {
            return false;
        }
        PlLinearExpression other = (PlLinearExpression) obj;
        return constant == other.constant && coefficients.equals(other.coefficients);
    }

    @Override
    public int hashCode() {
        return Objects.hash(coefficients, constant);
    }

    @Override
    public String toString() {
        return toClp();
    }
}
