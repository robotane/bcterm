package fr.univreunion.bcterm.examples;

/**
 * Functional (persistent) BST insertion — Kitten's {@code NonEmptyTable.put} in
 * miniature. The recursive descent rebuilds the spine: each branch returns a
 * fresh node wrapping the recursive result, so the recursive call and the
 * {@code <init>} of the wrapper node land in the SAME basic block (a multi-call
 * block), the shape the composed-call continuation does not cover.
 *
 * <ul>
 *   <li>{@code main_put} — the nested functional shape: {@code new NonEmpty(key,
 *       value, left.put(k, v), right)} compiles to one block holding both the
 *       virtual {@code put} dispatch and the constructor call. Terminating: the
 *       receiver of each recursive call is a {@code getfield} child of an
 *       acyclic tree.</li>
 *   <li>{@code main_put_split} — Kitten's exact source shape: the recursive
 *       result is hoisted into a local and compared against the old child
 *       ({@code if (r == left) return this}), which splits the compiler's
 *       blocks so each holds a single call.</li>
 *   <li>{@code main_put_spin} — divergence guard: the "descent" recurses on
 *       {@code this} instead of a child, so the same multi-call shape runs
 *       forever and must never be proved terminating.</li>
 * </ul>
 */
public class ImmutableBstPut {

    abstract static class Table {
        abstract Table put(String k, Object v);
        abstract Table putSplit(String k, Object v);
        abstract Table putSpin(String k, Object v);
    }

    static final class Empty extends Table {
        Table put(String k, Object v) { return new NonEmpty(k, v, this, this); }
        Table putSplit(String k, Object v) { return new NonEmpty(k, v, this, this); }
        Table putSpin(String k, Object v) { return new NonEmpty(k, v, this, this); }
    }

    static final class NonEmpty extends Table {
        final String key;
        final Object value;
        final Table left, right;

        NonEmpty(String k, Object v, Table l, Table r) {
            this.key = k; this.value = v; this.left = l; this.right = r;
        }

        /** Nested functional rebuild: recursive call + <init> in ONE block. */
        Table put(String k, Object v) {
            int c = k.compareTo(this.key);
            if (c < 0) return new NonEmpty(this.key, this.value, this.left.put(k, v), this.right);
            if (c > 0) return new NonEmpty(this.key, this.value, this.left, this.right.put(k, v));
            return new NonEmpty(k, v, this.left, this.right);
        }

        /** Kitten's NonEmptyTable.put: hoisted result + identity short-circuit. */
        Table putSplit(String k, Object v) {
            int c = k.compareTo(this.key);
            if (c < 0) {
                Table r = this.left.putSplit(k, v);
                if (r == this.left) return this;
                return new NonEmpty(this.key, this.value, r, this.right);
            }
            if (c > 0) {
                Table r = this.right.putSplit(k, v);
                if (r == this.right) return this;
                return new NonEmpty(this.key, this.value, this.left, r);
            }
            if (v == this.value) return this;
            return new NonEmpty(k, v, this.left, this.right);
        }

        /** Guard: recurses on THIS in the multi-call block — diverges. */
        Table putSpin(String k, Object v) {
            int c = k.compareTo(this.key);
            if (c < 0) return new NonEmpty(this.key, this.value, this.putSpin(k, v), this.right);
            return this;
        }
    }

    public static void main_put(String[] args) {
        Table t = new NonEmpty("m", "1", new Empty(), new Empty());
        t = t.put("g", "2");
        t = t.put("t", "3");
    }

    public static void main_put_split(String[] args) {
        Table t = new NonEmpty("m", "1", new Empty(), new Empty());
        t = t.putSplit("g", "2");
        t = t.putSplit("t", "3");
    }

    public static void main_put_spin(String[] args) {
        Table t = new NonEmpty("m", "1", new Empty(), new Empty());
        t = t.putSpin("a", "2"); // "a" < "m" forever: recurses on this — diverges
    }
}
