package fr.univreunion.bcterm.examples;

/**
 * Soundness fixture for audit U3 — static-field laundering in the cyclicity-effect
 * summary. A cyclic linked structure is stashed in a {@code static} field; a getter
 * returns it. The reaches-parameter abstraction tags the getter's result as
 * reaching no parameter, and the old {@code applyCall} inferred "reaches no cyclic
 * parameter ⟹ acyclic" — laundering the cyclic structure into an acyclic one. A
 * loop walking it would then be given a finite path length and falsely ranked.
 *
 * <p>The fix tags every reference {@code getstatic} with {@code STATIC_TAINT}, which
 * propagates through the return-reach summary and forbids the acyclic inference.
 */
public final class StaticCyclic {

    static final class Node {
        Node next;
    }

    /** A cyclic node: {@code self.next == self}. Stashed in a static field. */
    static Node CYCLE;

    static {
        Node n = new Node();
        n.next = n;          // putfield: self-loop → cyclic
        CYCLE = n;           // putstatic
    }

    /** Returns the static (cyclic) node. Reaches no parameter — the laundering source. */
    static Node fromStatic() {
        return CYCLE;        // getstatic
    }

    /**
     * Walks {@code fromStatic()}'s result. Because the structure is cyclic
     * ({@code next} loops to itself), this never terminates: a sound analysis must
     * report UNKNOWN. The old summary laundered the result acyclic, giving the walk
     * a finite path length and a spurious ranking.
     */
    static void walk() {
        Node n = fromStatic();
        while (n != null) {
            n = n.next;      // getfield on a cyclic structure: no progress
        }
    }
}
