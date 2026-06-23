package apron;

/**
 * Package-{@code apron} bridge that wraps an <em>owned</em> {@link Abstract0} into an
 * {@link Abstract1} over a chosen {@link Environment}, transferring ownership of the native
 * backing to the returned value. {@code Abstract1} keeps its dimension→name binding in its
 * {@code protected} {@code env}/{@code abs} fields and exposes a {@code private
 * Abstract1(Environment, Abstract0)} constructor; this helper lives in the same package so
 * it can reach the protected fields without reflection.
 *
 * <p>Used only by {@link fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron}'s optional
 * {@code -Dbcterm.abs0Compose} fast path, which drives sequential composition entirely at the
 * {@code Abstract0} (integer-dimension) level — replaying the very {@code Dimperm}/{@code
 * Dimchange} maps Apron itself derives from the environments — and needs to re-attach the
 * result to its positional variable names exactly once at the end. The dimension count of
 * {@code env} MUST equal that of {@code a0} (the caller guarantees this by construction).
 */
public final class Abs0Bridge {
    private Abs0Bridge() {}

    /**
     * Wraps {@code a0} into a fresh {@code Abstract1} over {@code env}, taking ownership of
     * {@code a0}'s native backing. The caller must not use or dispose {@code a0} afterwards
     * (it now lives inside the returned value). A throwaway top polyhedron allocated by the
     * public constructor is freed synchronously so no native memory leaks.
     */
    public static Abstract1 wrap(Manager man, Environment env, Abstract0 a0) throws ApronException {
        Abstract1 r = new Abstract1(man, env);   // allocates a ⊤ Abstract0 we immediately replace
        r.abs.dispose();                          // free the throwaway ⊤ backing now (not via Cleaner)
        r.abs = a0;                               // adopt the caller's owned polyhedron
        r.env = env;                              // (already set by the ctor; explicit for clarity)
        return r;
    }
}
