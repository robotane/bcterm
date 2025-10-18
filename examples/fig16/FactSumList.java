// Faithful reconstruction of TOPLAS 2010 Figure 16 program "FactSumList":
// sum of the factorials of a list's elements. Combines a path-length list
// traversal (outer) with a numerical factorial loop (inner); both terminate.
public class FactSumList {
    static class Node {
        int val;
        Node next;
    }
    static int fact(int n) {
        int r = 1;
        while (n > 1) { r = r * n; n = n - 1; }
        return r;
    }
    static int factSum(Node p) {
        int s = 0;
        while (p != null) {
            s = s + fact(p.val);
            p = p.next;
        }
        return s;
    }
    public static void main(String[] args) {
        factSum(null);
    }
}
