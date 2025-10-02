package fr.univreunion.bcterm.solver;

/**
 * A worst-case complexity bound produced by {@link KoatProver}: a symbolic upper
 * bound on the runtime (number of transition steps) plus its asymptotic class.
 *
 * <p>Example: KoAT prints {@code 2*Arg_0*Arg_1+5*Arg_0+3 {O(n^2)}} for a doubly
 * nested counted loop; {@link #bound} is the polynomial, {@link #bigO} is
 * {@code "O(n^2)"}. An unbounded (or unprovable) runtime is {@link #INFINITE}.
 */
public final class ComplexityResult {

    /** KoAT could not bound the runtime (reported {@code inf}). */
    public static final ComplexityResult INFINITE = new ComplexityResult("inf", "Infinity", false);
    /** Infrastructure failure (binary missing, parse error, timeout). */
    public static final ComplexityResult UNAVAILABLE = new ComplexityResult("?", "?", false);

    private final String bound;
    private final String bigO;
    private final boolean finite;

    private ComplexityResult(String bound, String bigO, boolean finite) {
        this.bound = bound;
        this.bigO = bigO;
        this.finite = finite;
    }

    /** A finite bound, e.g. {@code of("Arg_0+1", "O(n)")}. */
    public static ComplexityResult of(String bound, String bigO) {
        return new ComplexityResult(bound, bigO, true);
    }

    /** Symbolic upper bound on the step count (KoAT's {@code Arg_i} are the inputs). */
    public String bound() { return bound; }

    /** Asymptotic class, e.g. {@code "O(n)"}, {@code "O(n^2)"}, {@code "Infinity"}. */
    public String bigO() { return bigO; }

    /** True when KoAT proved a finite bound. */
    public boolean isFinite() { return finite; }

    @Override
    public String toString() {
        return finite ? bound + " {" + bigO + "}" : bigO;
    }
}
