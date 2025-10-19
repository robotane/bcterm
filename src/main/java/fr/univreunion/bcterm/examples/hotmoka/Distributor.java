package fr.univreunion.bcterm.examples.hotmoka;

/**
 * API-free skeleton of Hotmoka's {@code Distributor} (Fausto Spoto), for BCTerm
 * analysis. The Takamaka API is removed so the path-length analyser can ingest
 * plain bytecode, while the cost-determining structure is preserved:
 *
 * <ul>
 *   <li>{@code StorageList<PayableContract>} → a hand-rolled linked list ({@code Node.next});</li>
 *   <li>{@code payees.forEach(p -> p.receive(x))} → {@code while (p != null) { p.receive(x); p = p.next; }};</li>
 *   <li>{@code BigInteger} → {@code int}; {@code caller()/@Payable/@FromContract} → removed.</li>
 * </ul>
 *
 * All calls are instance (virtual) calls, matching BCTerm's receiver+args frame.
 * {@code distribute} walks the whole payee list once — the analogue of CASLOG's
 * {@code distribute/8} bound (cost {@code O(len(payees))}).
 */
public class Distributor {

    /** A payee: a list cell that can receive a transfer. */
    static class Node {
        Node next;
        void receive(int amount) { }   // payee.receive(amount) — stub (no transfer)
    }

    private Node payees;               // the StorageLinkedList of payees

    /** distribute: each payee receives {@code amount/size}; walk the whole list. */
    void distribute(int amount, int size) {
        if (size > 0) {
            int eachGets = amount / size;
            Node p = payees;
            while (p != null) {        // payees.forEach(...)
                p.receive(eachGets);
                p = p.next;
            }
        }
    }

    /** Build an acyclic payee list of length {@code n} (addAsPayee ×n), then distribute. */
    void main_distribute(int n, int amount) {
        Node head = null;
        int size = 0;
        for (int i = 0; i < n; i++) {
            Node node = new Node();
            node.next = head;
            head = node;
            size = size + 1;
        }
        payees = head;
        distribute(amount, size);
    }
}
