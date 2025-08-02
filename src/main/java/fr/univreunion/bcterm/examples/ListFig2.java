package fr.univreunion.bcterm.examples;

/**
 * Figure 2 from Spoto, Mesnard, Payet — TOPLAS 2010.
 *
 * A linked list of Objects with five recursive methods. The main method
 * creates a cyclic structure (l2.tail.tail = l2) and shows that all calls
 * on the acyclic list l1 still terminate.
 */
public class ListFig2 {

    private Object head;
    private ListFig2 tail;

    public ListFig2(Object head, ListFig2 tail) {
        this.head = head;
        this.tail = tail;
    }

    private void iter() {
        if (tail != null) tail.iter();
    }

    private ListFig2 append(ListFig2 other) {
        if (tail == null) return new ListFig2(head, other);
        else return new ListFig2(head, tail.append(other));
    }

    private ListFig2 reverseAcc(ListFig2 acc) {
        if (tail == null) return new ListFig2(head, acc);
        else return tail.reverseAcc(new ListFig2(head, acc));
    }

    private ListFig2 reverse() {
        if (tail == null) return this;
        else return tail.reverse().append(new ListFig2(head, null));
    }

    private ListFig2 alternate(ListFig2 other) {
        if (other == null) return this;
        else return new ListFig2(head, other.alternate(tail));
    }

    public static void main(String[] args) {
        ListFig2 l1 = new ListFig2(null, null);
        ListFig2 l2 = new ListFig2(null, new ListFig2(null, null));
        ListFig2 r = l1.alternate(l2);
        l2.tail.tail = l2;
        r = l1.append(l2);
        l1.iter();
        r = l1.reverseAcc(null);
        r = l1.reverse();
    }
}
