// Faithful reconstruction of TOPLAS 2010 Figure 16 program "BTree":
// recursive size of a binary tree. Terminates because each recursive call
// descends to a strictly shorter subtree (the path-length of left/right is
// strictly below the node's).
public class BTree {
    static class Node {
        Node left;
        Node right;
    }
    static int size(Node t) {
        if (t == null) return 0;
        return 1 + size(t.left) + size(t.right);
    }
    public static void main(String[] args) {
        size(null);
    }
}
