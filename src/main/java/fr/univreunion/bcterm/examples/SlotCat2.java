package fr.univreunion.bcterm.examples;

/**
 * Soundness fixture for audit U5 — category-2 JVM local-slot renumbering at the
 * call boundary. In a {@code static} method {@code spin(long pad, Node n)} the
 * {@code long} parameter occupies JVM local slots 0–1, so the reference parameter
 * {@code n} lives at slot <b>2</b>, not slot 1. The path-length model collapses a
 * cat-2 value to one operand-stack element, so the call passes two actuals
 * ({@code pad}, {@code n}); the divergent-call transition (Def 53 clause 6) must
 * route the second actual to the callee's <em>slot 2</em>. The old positional
 * binding (actual {@code k} → callee local {@code k}) bound {@code n} to the dead
 * high-half slot 1 and left slot 2 (the recursion variable) at 0, so the recursive
 * descent lost its argument and the diverging self-call looked like a terminating
 * sink.
 */
public final class SlotCat2 {

    static final class Node {
        Node next;
    }

    /**
     * Diverges whenever {@code n != null}: it recurses on the <em>same</em> node
     * (never advances {@code n = n.next}). A sound analysis must report UNKNOWN.
     * The recursion variable {@code n} is at JVM slot 2 (after the cat-2 {@code pad}).
     */
    static void spin(long pad, Node n) {
        if (n != null) {
            spin(pad, n);
        }
    }

    public static void main(Node n) {
        spin(0L, n);
    }
}
