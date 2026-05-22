package fr.univreunion.bcterm.examples;

/**
 * Integer instance field used as a loop counter, read and written <em>through
 * trivial accessor calls</em> {@code getF()}/{@code setF(x)} on a parameter
 * (B-field "field-through-summary", mirrors costa09-example_4). The counter never
 * appears as a local — it lives behind the getter/setter — so the loop is
 * unrankable until {@link fr.univreunion.bcterm.clp.AccessorFieldGhostPromotion} promotes the field to a
 * ghost local. See {@code AccessorFieldCounterTest}.
 */
public class AccessorFieldCounter {

    int f;

    public int getF() { return f; }

    public void setF(int v) { this.f = v; }

    /**
     * Counter behind accessor calls on the stable parameter path {@code c} —
     * terminates once {@code c.f} is tracked as a ghost: {@code c.setF(c.getF()-1)}
     * decreases it each iteration and the guard {@code c.getF() > 0} bounds it.
     */
    public static void countDown(AccessorFieldCounter c) {
        while (c.getF() > 0) {
            c.setF(c.getF() - 1);
        }
    }

    /**
     * Soundness barrier — two writers (mirrors the example_5 aliased cancel through
     * accessors): the field is also incremented through a second reference {@code x}
     * that may alias {@code c}. If {@code x == c} the increment cancels the decrement
     * and the loop diverges, so the "exactly one setter" gate must refuse promotion
     * and the verdict must stay UNKNOWN.
     */
    public static void aliasedCancel(AccessorFieldCounter c, AccessorFieldCounter x) {
        while (c.getF() > 0) {
            c.setF(c.getF() - 1);
            x.setF(x.getF() + 1);
        }
    }

    /**
     * Soundness barrier — guard and decrement on different paths: the loop is guarded
     * by {@code c.getF()} but only {@code d.getF()} is decremented. If {@code c != d}
     * the guard value never changes and the loop diverges, so the receiver-path match
     * must leave the guard read free (unmapped) and the verdict must stay UNKNOWN.
     */
    public static void differentPathGuard(AccessorFieldCounter c, AccessorFieldCounter d) {
        while (c.getF() > 0) {
            d.setF(d.getF() - 1);
        }
    }
}
