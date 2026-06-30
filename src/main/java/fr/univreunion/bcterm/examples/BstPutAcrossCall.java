package fr.univreunion.bcterm.examples;

/**
 * M2 fixture — non-cyclicity preserved across an intermediate pure call
 * (TOPLAS 2010 §4.1: the update/constancy component keeps a variable
 * non-cyclical across a call that cannot modify anything reachable from it).
 *
 * <p>{@link Node#put} mirrors Kitten's {@code NonEmptyTable.put}: the recursive
 * descent reads the children through {@code getfield} AFTER a call to
 * {@code Key.compareTo}, whose arguments ({@code k} and {@code this.key}) share
 * with the receiver. A call rule that kills non-cyclicity for everything sharing
 * with the arguments degrades the child getfields from strict
 * ({@code child < this}) to non-strict, and the recursion no longer ranks.
 * {@code compareTo} is pure — it updates nothing — so with update information
 * the receiver stays non-cyclical and the getfields stay strict.
 *
 * <ul>
 *   <li>{@code main_put_inline} — control: same descent with an inline {@code int}
 *       comparison (no call); provable at HEAD.</li>
 *   <li>{@code main_put} — control: the comparison callee ({@code Key.compareTo})
 *       is LOADED, so the {@code CyclicityEffects} fixpoint already knows it
 *       mutates nothing and the NC fact survives.</li>
 *   <li>{@code main_put_string} — the M2 discriminant, Kitten's exact shape
 *       ({@code NonEmptyTable.put}): the comparison callee is the EXTERNAL
 *       {@code java.lang.String.compareTo}. With no loaded summary the NC call
 *       rule degrades to "every argument may be mutated" and the receiver's NC
 *       dies, even though {@code JdkCallEffects} whitelists {@code compareTo} as
 *       a pure observer — the rule just never consults it.</li>
 *   <li>{@code main_put_tangled} — soundness guard: the intermediate call
 *       {@code Key.graft(this)} REALLY mutates the tree ({@code n.left = n}), the
 *       descent diverges and must never be proved terminating, with or without
 *       the refinement.</li>
 * </ul>
 */
public class BstPutAcrossCall {

    static final class Key {
        int v;
        Key(int v) { this.v = v; }

        /** Pure: reads two int fields, updates nothing. */
        int compareTo(Key other) { return this.v - other.v; }

        /** Impure guard: ties a self-loop under {@code n}. */
        void graft(Node n) { n.left = n; }
    }

    static final class Node {
        Key key;
        String skey;
        Node left, right;
        int ikey;
        Node(Key k) { this.key = k; this.ikey = k.v; this.skey = ""; }

        /** Descends via getfield AFTER the pure compareTo call (the M2 shape). */
        void put(Key k) {
            int c = k.compareTo(this.key);
            if (c < 0) {
                Node child = this.left;
                if (child != null) child.put(k); else this.left = new Node(k);
            } else if (c > 0) {
                Node child = this.right;
                if (child != null) child.put(k); else this.right = new Node(k);
            }
        }

        /** Control: same descent, comparison inlined — no call to lose NC across. */
        void putInline(Key k) {
            int c = k.v - this.ikey;
            if (c < 0) {
                Node child = this.left;
                if (child != null) child.putInline(k); else this.left = new Node(k);
            } else if (c > 0) {
                Node child = this.right;
                if (child != null) child.putInline(k); else this.right = new Node(k);
            }
        }

        /** Kitten's NonEmptyTable.put shape: EXTERNAL String.compareTo before the descent. */
        void putString(String k) {
            int c = k.compareTo(this.skey);
            if (c < 0) {
                Node child = this.left;
                if (child != null) child.putString(k);
            } else if (c > 0) {
                Node child = this.right;
                if (child != null) child.putString(k);
            }
        }

        /** Guard: the intermediate call cyclifies the receiver — diverges. */
        void putTangled(Key k) {
            k.graft(this);           // this.left = this
            Node child = this.left;
            if (child != null) child.putTangled(k);
        }
    }

    public static void main_put(String[] args) {
        Node root = new Node(new Key(5));
        root.put(new Key(3));
        root.put(new Key(8));
        root.put(new Key(1));
    }

    public static void main_put_inline(String[] args) {
        Node root = new Node(new Key(5));
        root.putInline(new Key(3));
        root.putInline(new Key(8));
        root.putInline(new Key(1));
    }

    public static void main_put_string(String[] args) {
        Node root = new Node(new Key(5));
        root.skey = "m";
        root.putString("g");
        root.putString("t");
    }

    public static void main_put_tangled(String[] args) {
        Node root = new Node(new Key(5));
        root.putTangled(new Key(3)); // diverges on the grafted self-loop
    }
}
