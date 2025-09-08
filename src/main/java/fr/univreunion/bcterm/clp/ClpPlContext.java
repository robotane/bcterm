package fr.univreunion.bcterm.clp;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * Call context used to specialize CLP(PL) predicates.
 *
 * <p>Two independent refinements of a method's worst-case calling assumptions,
 * both recorded as call-site evidence (Spoto-Mesnard-Payet TOPLAS 2010):
 * <ul>
 *   <li><b>non-cyclic inputs</b> — callee input local indices proven acyclic at
 *       the call site (drives the strict getfield decrease, Def 37);</li>
 *   <li><b>disjoint input pairs</b> — unordered pairs of callee input locals
 *       proven <em>not to share</em> at the call site (Secci-Spoto sharing). The
 *       <em>default</em> (no pair listed) is the sound worst case: every pair of
 *       reference inputs <em>may</em> share, so a destructive {@code putfield}
 *       on one argument may grow a structure another argument iterates. Listing
 *       a pair as disjoint restores the precision needed to prove termination of
 *       e.g. {@code sh1.expand(sh2)} when the arguments are independent.</li>
 * </ul>
 *
 * <p>A pair {@code (i, j)} with {@code i < j} is encoded as {@code i*1000 + j}.
 */
final class ClpPlContext implements Comparable<ClpPlContext> {

    static final ClpPlContext DEFAULT =
            new ClpPlContext(Collections.<Integer>emptySet(), Collections.<Long>emptySet());

    private static final long PAIR_BASE = 1000L;

    private final Set<Integer> nonCyclicInputs;
    private final Set<Long> disjointInputs;

    private ClpPlContext(Set<Integer> nonCyclicInputs, Set<Long> disjointInputs) {
        this.nonCyclicInputs = Collections.unmodifiableSet(
                new LinkedHashSet<Integer>(new TreeSet<Integer>(nonCyclicInputs)));
        this.disjointInputs = Collections.unmodifiableSet(
                new LinkedHashSet<Long>(new TreeSet<Long>(disjointInputs)));
    }

    static ClpPlContext of(Set<Integer> nonCyclicInputs, Set<Long> disjointInputs) {
        if (nonCyclicInputs.isEmpty() && disjointInputs.isEmpty()) return DEFAULT;
        return new ClpPlContext(nonCyclicInputs, disjointInputs);
    }

    static long pairKey(int i, int j) {
        int lo = Math.min(i, j), hi = Math.max(i, j);
        return lo * PAIR_BASE + hi;
    }

    Set<Integer> nonCyclicInputs() {
        return nonCyclicInputs;
    }

    Set<Long> disjointInputs() {
        return disjointInputs;
    }

    boolean disjoint(int i, int j) {
        return disjointInputs.contains(pairKey(i, j));
    }

    String suffix() {
        if (nonCyclicInputs.isEmpty() && disjointInputs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        if (!nonCyclicInputs.isEmpty()) {
            sb.append("__nc");
            for (Integer i : nonCyclicInputs) sb.append("_l").append(i.intValue());
        }
        if (!disjointInputs.isEmpty()) {
            sb.append("__sj");
            for (Long key : disjointInputs) {
                long k = key.longValue();
                sb.append('_').append(k / PAIR_BASE).append('_').append(k % PAIR_BASE);
            }
        }
        return sb.toString();
    }

    @Override
    public int compareTo(ClpPlContext other) {
        return suffix().compareTo(other.suffix());
    }

    @Override
    public boolean equals(Object obj) {
        if (!(obj instanceof ClpPlContext)) return false;
        ClpPlContext o = (ClpPlContext) obj;
        return nonCyclicInputs.equals(o.nonCyclicInputs) && disjointInputs.equals(o.disjointInputs);
    }

    @Override
    public int hashCode() {
        return 31 * nonCyclicInputs.hashCode() + disjointInputs.hashCode();
    }

    @Override
    public String toString() {
        return nonCyclicInputs.toString() + (disjointInputs.isEmpty() ? "" : " disjoint" + disjointInputs);
    }
}
