package fr.univreunion.bcterm.clp;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * Non-cyclicity context used to specialize CLP(PL) predicates.
 *
 * <p>The set contains callee input local indexes that are proven non-cyclic at
 * the call site.  Static non-cyclical types are still added by
 * {@link fr.univreunion.bcterm.analysis.cyclicity.BytecodeCyclicityAnalysis};
 * this context records call-site evidence for reference inputs.
 */
final class ClpPlContext implements Comparable<ClpPlContext> {

    static final ClpPlContext DEFAULT = new ClpPlContext(Collections.<Integer>emptySet());

    private final Set<Integer> nonCyclicInputs;

    private ClpPlContext(Set<Integer> nonCyclicInputs) {
        this.nonCyclicInputs = Collections.unmodifiableSet(
                new LinkedHashSet<Integer>(new TreeSet<Integer>(nonCyclicInputs)));
    }

    static ClpPlContext of(Set<Integer> nonCyclicInputs) {
        if (nonCyclicInputs.isEmpty()) return DEFAULT;
        return new ClpPlContext(nonCyclicInputs);
    }

    Set<Integer> nonCyclicInputs() {
        return nonCyclicInputs;
    }

    String suffix() {
        if (nonCyclicInputs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("__nc");
        for (Integer i : nonCyclicInputs) sb.append("_l").append(i.intValue());
        return sb.toString();
    }

    @Override
    public int compareTo(ClpPlContext other) {
        if (nonCyclicInputs.isEmpty() && !other.nonCyclicInputs.isEmpty()) return -1;
        if (!nonCyclicInputs.isEmpty() && other.nonCyclicInputs.isEmpty()) return 1;
        return suffix().compareTo(other.suffix());
    }

    @Override
    public boolean equals(Object obj) {
        if (!(obj instanceof ClpPlContext)) return false;
        return nonCyclicInputs.equals(((ClpPlContext) obj).nonCyclicInputs);
    }

    @Override
    public int hashCode() {
        return nonCyclicInputs.hashCode();
    }

    @Override
    public String toString() {
        return nonCyclicInputs.toString();
    }
}
