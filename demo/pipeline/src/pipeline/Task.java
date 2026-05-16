package pipeline;

/**
 * A node of a singly-linked chain of sub-tasks. Kept top-level (not nested) so that its
 * recursive self-call in {@link #totalCost} is resolved as genuine recursion by the analyser.
 */
public final class Task {

    final String name;
    final int cost;
    Task next;

    public Task(String name, int cost, Task next) {
        this.name = name;
        this.cost = cost;
        this.next = next;
    }

    /**
     * Sums the cost of this task and every following one.
     *
     * <p>Terminates iff the {@code next}-chain is acyclic: a cyclic chain would recurse
     * forever. Open-world the heap could hold a cycle, so this is UNKNOWN; under the STRUCTURAL
     * precondition "this acyclic" it ranks, and the analyser reports it "terminates under an
     * unverified precondition" ("requires this acyclic") — the precondition is demanded by the
     * proof, not checked against the call sites. {@link Pipeline#main} deliberately builds a
     * cyclic chain elsewhere in the heap, which is what keeps the open-world proof out of reach.
     */
    int totalCost() {
        if (next == null) {
            return cost;
        }
        return cost + next.totalCost();
    }
}
