package fr.univreunion.bcterm.examples;

/**
 * A {@code static} method whose name is <em>not</em> {@code main}. It exercises
 * the access-flag-based receiver-arity computation: a static method has no
 * {@code this}, so its first local is the first parameter. The old name-based
 * heuristic (static iff the name starts with {@code "main"}) wrongly treated
 * {@code walk} as virtual and reserved a phantom receiver slot, misaligning every
 * local of the method; reading {@code ACC_STATIC} from the access flags fixes it.
 */
public class StaticTraversal {
    public StaticTraversal next;

    public StaticTraversal(StaticTraversal next) { this.next = next; }

    /** Static, not named {@code main}: walks an acyclic chain to null. */
    static void walk(StaticTraversal n) {
        while (n != null) n = n.next;
    }

    public static void main_static(String[] args) {
        walk(new StaticTraversal(new StaticTraversal(new StaticTraversal(null))));
    }
}
