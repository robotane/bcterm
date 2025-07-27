package fr.univreunion.bcterm.fixtures;

public class LinkedList {
    public int value;
    public LinkedList next;

    public LinkedList(int value, LinkedList next) {
        this.value = value;
        this.next = next;
    }

    public int getValue() {
        return this.value;
    }

    public LinkedList getNext() {
        return this.next;
    }

    public int size() {
        if (this.next == null) return 1;
        return 1 + this.next.size();
    }

    public void append(int value) {
        LinkedList cursor = this;
        while (cursor.next != null) {
            cursor = cursor.next;
        }
        cursor.next = new LinkedList(value, null);
    }

    public static void main(String[] args) {
        LinkedList l1 = new LinkedList(1, null);
        l1.append(2);
        l1.append(3);
        int size = l1.size();
    }
}
