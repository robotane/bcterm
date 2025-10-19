package fr.univreunion.bcterm.examples.hotmoka;

/**
 * API-free skeleton of Hotmoka's {@code GradualPonzi} (Fausto Spoto), for BCTerm.
 * Takamaka API removed, cost-determining structure preserved:
 * {@code investors} (a {@code StorageList}) → a linked list ({@code Node.next});
 * {@code investors.forEach(i -> i.receive(x))} → {@code while (i != null) { …; i = i.next; }};
 * {@code BigInteger} → {@code int}; {@code require/caller/@Payable} → removed.
 *
 * <p>{@code invest} walks the whole investor list once — cost {@code O(len(investors))}.
 */
public class GradualPonzi {

    static class Node {
        Node next;
        void receive(int amount) { }
    }

    private Node investors;
    private int size;

    /** invest: pay each existing investor {@code amount/size}, then append the new one. */
    void invest(int amount) {
        int eachInvestorGets = amount / size;
        Node i = investors;
        while (i != null) {            // investors.forEach(...)
            i.receive(eachInvestorGets);
            i = i.next;
        }
        Node me = new Node();          // investors.add(caller())
        me.next = investors;
        investors = me;
        size = size + 1;
    }

    /** Build {@code n} investors, then one invest pass over them. */
    void main_invest(int n, int amount) {
        Node head = null;
        int s = 0;
        for (int k = 0; k < n; k++) {
            Node node = new Node();
            node.next = head;
            head = node;
            s = s + 1;
        }
        investors = head;
        size = s;
        invest(amount);
    }
}
