package fr.univreunion.bcterm.examples;

/**
 * A <em>recursive</em> value-returning method whose result is then traversed in a
 * loop — the case that the Def 50/51 polyhedral callee return summary uniquely
 * closes.
 *
 * <p>{@link #drop()} is recursive and returns an existing sub-chain (no fresh
 * construction), so its input→return relation is {@code RET ≤ len(this)}. A
 * caller that walks that result ({@link #walkDropped()}) can only be proved
 * terminating once that inductive bound is injected at the recursive call site:
 * the plain return-value threading (exit-block {@code RET = …}) is not enough,
 * because the bound is not derived across the recursion without it. With the summary
 * injected ({@code RET ≤ len(this)}) the {@code while} loop ranks on the result's
 * (finite) path length.
 *
 * <p>The cyclic entry ({@link #main_walk_cyclic}) is a soundness guard: there
 * {@code drop} diverges and the walk is over a cyclic chain, so termination must
 * <em>not</em> be proved.
 */
public class RecReturnTraversal {
    public RecReturnTraversal next;

    public RecReturnTraversal(RecReturnTraversal next) { this.next = next; }

    /** Recursive; returns an existing suffix of {@code this} (no construction). */
    public RecReturnTraversal drop() {
        if (next == null) return this;
        return next.drop();
    }

    /** Traverses the result of the recursive {@link #drop()} in a loop. */
    public void walkDropped() {
        RecReturnTraversal c = drop();
        while (c != null) c = c.next;
    }

    public static void main_walk(String[] args) {
        RecReturnTraversal c = new RecReturnTraversal(
                new RecReturnTraversal(new RecReturnTraversal(null)));
        c.walkDropped();
    }

    public static void main_walk_cyclic(String[] args) {
        RecReturnTraversal c = new RecReturnTraversal(null);
        c.next = c;            // cycle
        c.walkDropped();
    }
}
