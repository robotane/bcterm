package fr.univreunion.bcterm.examples;

/**
 * Linked list of {@code Object}s with recursive methods — Figure 2 of
 * Spoto-Mesnard-Payet TOPLAS 2010 (p.8). The paper reports that <em>all</em>
 * calls inside this class terminate, even though {@code l2.tail.tail = l2}
 * inside {@code main} creates a cyclical list: the cyclicity of {@code l2} does
 * not affect {@code append}, whose termination depends on the (acyclic)
 * implicit {@code this} argument.
 *
 * <p>Renamed {@code ListEx} (not {@code List}) to avoid clashing with
 * {@code java.util.List}; the analysis and report are identical modulo the name.
 */
public class ListEx {
    private Object head;
    private ListEx tail;

    public ListEx(Object head, ListEx tail) {
        this.head = head;
        this.tail = tail;
    }

    private void iter() {
        if (tail != null) tail.iter();
    }

    private ListEx append(ListEx other) {
        if (tail == null) return new ListEx(head, other);
        else return new ListEx(head, tail.append(other));
    }

    private ListEx reverseAcc(ListEx acc) {
        if (tail == null) return new ListEx(head, acc);
        else return tail.reverseAcc(new ListEx(head, acc));
    }

    private ListEx reverse() {
        if (tail == null) return this;
        else return tail.reverse().append(new ListEx(head, null));
    }

    private ListEx alternate(ListEx other) {
        if (other == null) return this;
        else return new ListEx(head, other.alternate(tail));
    }

    public static void main(String[] args) {
        ListEx l1 = new ListEx(new Object(), new ListEx(new Object(), null));
        ListEx l2 = new ListEx(new Object(), new ListEx(new Object(), null));
        l1.alternate(l2);
        l2.tail.tail = l2;
        l1.append(l2);
        l1.iter();
        l1.reverseAcc(null);
        l1.reverse();
    }
}
