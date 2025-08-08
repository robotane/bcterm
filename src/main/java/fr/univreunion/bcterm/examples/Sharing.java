package fr.univreunion.bcterm.examples;

public class Sharing {
    public Sharing next;

    public Sharing(Sharing next) {
        this.next = next;
    }

    public void expand(Sharing next) {
        Sharing cursor = this;
        while (cursor != null) {
            next.next = new Sharing(null);
            next = next.next;
            cursor = cursor.next;
        }
    }

    public static void main_term(String[] args) {
        Sharing l1 = new Sharing(new Sharing(new Sharing(null)));
        Sharing l2 = new Sharing(new Sharing(null));
        l1.expand(l2);
    }

    public static void main_cycle(String[] args) {
        Sharing a = new Sharing(null);
        Sharing b = new Sharing(a);
        Sharing c = new Sharing(b);

        Sharing d = new Sharing(null);
        Sharing e = new Sharing(d);
        e.next.next = e;

        d.expand(c);
    }
}
