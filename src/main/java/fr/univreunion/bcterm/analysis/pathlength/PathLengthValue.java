package fr.univreunion.bcterm.analysis.pathlength;

/**
 * An element of the path-length abstract domain {0, 1, 2, ..., ω}.
 *
 * The path-length of a variable x is the height of the longest acyclic
 * pointer chain reachable from x:
 *   PL(null)           = 0
 *   PL(ref to object o) = 1 + max over all fields f of PL(o.f)
 *
 * ω represents "possibly infinite" (cyclic structure or unknown bound).
 * The domain is totally ordered: 0 ≤ 1 ≤ 2 ≤ ... ≤ ω.
 * The LUB (join) is the maximum.
 */
public class PathLengthValue {

    private static final int OMEGA_INT = Integer.MAX_VALUE;

    public static final PathLengthValue ZERO  = new PathLengthValue(0);
    public static final PathLengthValue ONE   = new PathLengthValue(1);
    public static final PathLengthValue OMEGA = new PathLengthValue(OMEGA_INT);

    private final int value;

    public PathLengthValue(int value) {
        this.value = Math.max(0, value);
    }

    public boolean isOmega() {
        return value == OMEGA_INT;
    }

    public int getValue() {
        return value;
    }

    /** LUB = max. */
    public PathLengthValue lub(PathLengthValue other) {
        if (this.isOmega() || other.isOmega()) return OMEGA;
        return new PathLengthValue(Math.max(this.value, other.value));
    }

    /** Successor: n+1, ω+1 = ω. */
    public PathLengthValue increment() {
        if (isOmega() || value >= OMEGA_INT - 1) return OMEGA;
        return new PathLengthValue(value + 1);
    }

    /** Predecessor: n-1 (min 0), ω-1 = ω. */
    public PathLengthValue decrement() {
        if (isOmega()) return OMEGA;
        if (value == 0) return ZERO;
        return new PathLengthValue(value - 1);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof PathLengthValue)) return false;
        return this.value == ((PathLengthValue) obj).value;
    }

    @Override
    public int hashCode() {
        return value;
    }

    @Override
    public String toString() {
        return isOmega() ? "ω" : String.valueOf(value);
    }
}
