package fr.univreunion.bcterm.examples;

/**
 * Soundness fixture for audit U6 — actual↔actual sharing across a call. A callee
 * can link two reference parameters through the heap; after the call the caller's
 * two arguments may share. The sharing analysis only linked the call result (and a
 * constructor's receiver) to the actuals, so a {@code void} callee with two
 * reference arguments left them wrongly disjoint.
 */
public final class ArgShare {

    static final class Node {
        Node next;
    }

    /** Links its two reference parameters: after this, {@code x} and {@code y} share. */
    static void link(Node x, Node y) {
        x.next = y;
    }

    /**
     * Calls the void linker on two initially-disjoint nodes. After the call {@code a}
     * and {@code b} must be recorded as may-share (the callee spliced them together).
     */
    static void caller(Node a, Node b) {
        link(a, b);
        a.next = b;   // a putfield AFTER the call: its affected-set must include b
    }
}
