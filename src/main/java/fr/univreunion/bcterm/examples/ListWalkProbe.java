package fr.univreunion.bcterm.examples;

/**
 * Diagnostic probe for the field-acyclicity path-length lever (corpus
 * triage). All four methods walk an acyclic singly-linked list with the same
 * loop {@code while (p != null) p = p.next}; they differ only in WHERE the list
 * comes from, isolating which path-length context loses the {@code getfield}
 * length decrease that makes the traversal rankable.
 *
 * <ul>
 *   <li>{@link #walkLocal} — list built and walked in the same method (baseline:
 *       FreshCyclic.walkChain proves this, so it should TERMINATE);</li>
 *   <li>{@link #mainParam} → {@link #walkParam} — acyclic list passed as an arg
 *       (tests non-cyclic-parameter context propagation into the callee);</li>
 *   <li>{@link #mainField} → {@link #walkField} — acyclic list stored in a field of
 *       a non-cyclic receiver (tests field-acyclicity propagation — the suspected gap).</li>
 * </ul>
 */
public class ListWalkProbe {

    static class Node { Node next; void recv() { } }

    private static Node buildAcyclic(int n) {
        Node head = null;
        for (int i = 0; i < n; i++) { Node x = new Node(); x.next = head; head = x; }
        return head;
    }

    /** Baseline: build and walk locally — fresh acyclic chain in one frame. */
    static void walkLocal(int n) {
        Node p = buildAcyclic(n);
        while (p != null) p = p.next;
    }

    /** Walk a list received as a parameter (shape unknown in isolation). */
    static void walkParam(Node p) {
        while (p != null) p = p.next;
    }

    static void observe(Node n) { }   // pure stub, like Hotmoka's payee.receive(amount)

    /** Build INLINE, walk locally, but CALL a method on each node in the loop body. */
    static void walkLocalCall(int n) {
        Node head = null;
        for (int i = 0; i < n; i++) { Node x = new Node(); x.next = head; head = x; }
        Node p = head;
        while (p != null) { observe(p); p = p.next; }
    }

    /** Build INLINE, walk locally, but call an INSTANCE method ON the node (receiver = p). */
    static void walkLocalRecv(int n) {
        Node head = null;
        for (int i = 0; i < n; i++) { Node x = new Node(); x.next = head; head = x; }
        Node p = head;
        while (p != null) { p.recv(); p = p.next; }   // virtual call, receiver p — as in Hotmoka
    }

    /** Caller establishes an acyclic argument, then walks it. */
    static void mainParam(int n) {
        walkParam(buildAcyclic(n));
    }

    /** Build the acyclic list INLINE (no helper call), then walk it locally. */
    static void walkLocalInline(int n) {
        Node head = null;
        for (int i = 0; i < n; i++) { Node x = new Node(); x.next = head; head = x; }
        Node p = head;
        while (p != null) p = p.next;
    }

    /** Build INLINE, then pass to the traversal callee (isolates call-site propagation). */
    static void mainParamInline(int n) {
        Node head = null;
        for (int i = 0; i < n; i++) { Node x = new Node(); x.next = head; head = x; }
        walkParam(head);
    }

    private Node field;

    /** Walk a list held in an instance field (shape unknown in isolation). */
    void walkField() {
        Node p = field;
        while (p != null) p = p.next;
    }

    /** Caller stores an acyclic list in the field of a non-cyclic receiver, then walks it. */
    void mainField(int n) {
        field = buildAcyclic(n);
        walkField();
    }
}
