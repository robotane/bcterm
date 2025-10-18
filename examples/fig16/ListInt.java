// Faithful reconstruction of TOPLAS 2010 Figure 16 program "ListInt":
// a linked list of integers, summed by traversal. Terminates by the path-length
// of the cursor; the integer field carries no termination role.
public class ListInt {
    static class Node {
        int val;
        Node next;
    }
    static int sum(Node p) {
        int s = 0;
        while (p != null) {
            s = s + p.val;
            p = p.next;
        }
        return s;
    }
    public static void main(String[] args) {
        sum(null);
    }
}
