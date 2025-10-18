// Faithful reconstruction of TOPLAS 2010 Figure 16 program "BinarySearchTree":
// iterative search down a BST. Terminates because the cursor descends one level
// per iteration — its path-length strictly decreases.
public class BinarySearchTree {
    static class Node {
        int key;
        Node left;
        Node right;
    }
    static boolean contains(Node t, int k) {
        while (t != null) {
            if (k == t.key) return true;
            if (k < t.key) t = t.left;
            else t = t.right;
        }
        return false;
    }
    public static void main(String[] args) {
        contains(null, 5);
    }
}
