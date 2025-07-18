package fr.univreunion.bcterm.analysis.fixpoint;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Utilities for joining abstract JVM operand stacks at CFG convergence points.
 */
public final class StackFrameMerge {
    private StackFrameMerge() {
    }

    public static Map<String, String> rightToLeftStackRenaming(List<String> leftStack, List<String> rightStack) {
        if (leftStack.size() != rightStack.size()) {
            throw new IllegalStateException("Cannot join abstract states with different stack heights: "
                    + leftStack.size() + " vs " + rightStack.size());
        }

        Map<String, String> renaming = new LinkedHashMap<>();
        for (int i = 0; i < leftStack.size(); i++) {
            String left = leftStack.get(i);
            String right = rightStack.get(i);
            if (!left.equals(right)) {
                String previous = renaming.putIfAbsent(right, left);
                if (previous != null && !previous.equals(left)) {
                    throw new IllegalStateException("Cannot rename right stack variable " + right
                            + " to both " + previous + " and " + left);
                }
            }
        }
        return renaming;
    }
}
