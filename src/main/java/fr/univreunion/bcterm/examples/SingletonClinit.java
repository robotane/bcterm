package fr.univreunion.bcterm.examples;

/**
 * Singleton-in-superclass initialiser — Kitten's {@code tables.Table} in
 * miniature. {@code Table.&lt;clinit&gt;} runs {@code new Leaf()}: the clinit
 * trigger injection sees owner {@code Leaf}, whose {@code &lt;clinit&gt;} is not
 * declared, and inherited resolution walks up to {@code Table.&lt;clinit&gt;}
 * itself — a fabricated self-trigger. The resulting self-loop is an unguarded
 * havoc cycle, so EVERY method that touches a {@code Table} static (or {@code
 * new}s a subclass) imports a spurious infinite run and drops to UNKNOWN — in
 * Kitten that is {@code NonEmptyTable.put} and the straight-line
 * {@code NonEmptyTable.&lt;init&gt;(String,Object)}. By JLS §12.4.2 a class
 * initialiser re-triggering its own class is a no-op (initialisation is already
 * in progress), so the self-trigger must not be injected.
 *
 * <ul>
 *   <li>{@code main_read} — straight-line read of the singleton; UNKNOWN at the
 *       buggy HEAD purely through the imported clinit self-loop.</li>
 *   <li>{@code main_add} — the functional BST descent over the singleton-backed
 *       tree (the {@code NonEmptyTable.put} shape).</li>
 * </ul>
 */
public class SingletonClinit {

    abstract static class Table {
        private static final Table EMPTY = new Leaf();
        static Table empty() { return EMPTY; }
        abstract Table add(String k);
    }

    static final class Leaf extends Table {
        Table add(String k) { return new Node(k, empty(), empty()); }
    }

    static final class Node extends Table {
        final String key;
        final Table left, right;

        Node(String k, Table l, Table r) { this.key = k; this.left = l; this.right = r; }

        Table add(String k) {
            int c = k.compareTo(this.key);
            if (c < 0) return new Node(this.key, this.left.add(k), this.right);
            if (c > 0) return new Node(this.key, this.left, this.right.add(k));
            return this;
        }
    }

    public static void main_read(String[] args) {
        Table t = Table.empty();
    }

    public static void main_add(String[] args) {
        Table t = Table.empty();
        t = t.add("m");
        t = t.add("g");
    }
}
