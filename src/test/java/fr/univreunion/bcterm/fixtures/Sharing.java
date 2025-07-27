package fr.univreunion.bcterm.fixtures;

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
}
