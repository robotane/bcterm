// Faithful reconstruction of TOPLAS 2010 Figure 16 program "List":
// a singly-linked list traversal. Terminates by the path-length of the cursor
// (acyclic list) strictly decreasing on each `p = p.next`.
public class List {
    static class Node {
        Node next;
    }
    static int length(Node p) {
        int c = 0;
        while (p != null) {
            c = c + 1;
            p = p.next;
        }
        return c;
    }
    public static void main(String[] args) {
        length(null);
    }
}
