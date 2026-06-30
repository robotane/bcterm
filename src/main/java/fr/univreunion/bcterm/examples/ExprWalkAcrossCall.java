package fr.univreunion.bcterm.examples;

/**
 * M1 fixture — caller-frame survivors across a call to a type-disjoint callee
 * (TOPLAS 2010, Definition 44, sets US/UL).
 *
 * <p>A mutual visitor family ({@link Neg}/{@link Add}/{@link Leaf}) descends a tree
 * through {@code getfield} then dispatches on the child. Between the {@code getfield}
 * and the dispatch sits a utility call {@code acc.bump()} whose receiver type
 * {@link Acc} reaches only {@code int}: the callee cannot touch anything reachable
 * from an {@link Expr}, so the stashed child (and its strict path-length bound
 * {@code child < this}) must survive the call. A may-share test that ignores type
 * reachability havocs the child at the {@code bump} continuation and the descent
 * thread is lost — the Kitten {@code translate} mechanism in miniature.
 *
 * <ul>
 *   <li>{@code main_quiet} — control: same descent WITHOUT the utility call; provable
 *       at HEAD, pinning that the only obstacle in the other entries is the call.</li>
 *   <li>{@code main_walk_neg}, {@code main_walk_mixed} — the M1 discriminants:
 *       UNKNOWN while call effects are type-blind, TERMINATES once the survivor
 *       test knows {@code Acc} cannot reach {@code Expr}.</li>
 *   <li>{@code main_spin} — soundness guard: the utility {@code Spin.grow(child)}
 *       REALLY mutates the walked structure (same type, keeps the chain from
 *       shrinking), so the walk diverges and must never be proved terminating,
 *       with or without the refinement.</li>
 * </ul>
 */
public class ExprWalkAcrossCall {

    /** Type-disjoint utility: reaches only {@code int}, never an {@link Expr}. */
    static final class Acc {
        int count;
        void bump() { count++; }
    }

    abstract static class Expr {
        abstract int walk(Acc acc);
    }

    static final class Leaf extends Expr {
        int v;
        Leaf(int v) { this.v = v; }
        @Override int walk(Acc acc) {
            acc.bump();
            return v;
        }
    }

    static final class Neg extends Expr {
        Expr sub;
        Neg(Expr sub) { this.sub = sub; }
        @Override int walk(Acc acc) {
            Expr child = this.sub;   // strict descent: child < this
            acc.bump();              // utility call between getfield and dispatch
            return -child.walk(acc);
        }
    }

    static final class Add extends Expr {
        Expr l, r;
        Add(Expr l, Expr r) { this.l = l; this.r = r; }
        @Override int walk(Acc acc) {
            Expr a = this.l;
            Expr b = this.r;
            acc.bump();
            return a.walk(acc) + b.walk(acc);
        }
    }

    // ---------------------------------------------------------------------
    // Control family: identical descent, no utility call.
    // ---------------------------------------------------------------------

    abstract static class QExpr {
        abstract int qwalk();
    }

    static final class QLeaf extends QExpr {
        int v;
        QLeaf(int v) { this.v = v; }
        @Override int qwalk() { return v; }
    }

    static final class QNeg extends QExpr {
        QExpr sub;
        QNeg(QExpr sub) { this.sub = sub; }
        @Override int qwalk() {
            QExpr child = this.sub;
            return -child.qwalk();
        }
    }

    // ---------------------------------------------------------------------
    // Soundness guard: the utility call REALLY mutates the walked structure.
    // ---------------------------------------------------------------------

    static final class Spin {
        Spin sub;
        Spin(Spin sub) { this.sub = sub; }

        /** Grows the chain below {@code s}: the walk never runs out of nodes. */
        static void grow(Spin s) {
            if (s != null) s.sub = new Spin(s.sub);
        }

        int spin(Acc acc) {
            Spin child = this.sub;
            grow(child);             // same-type mutation: child must NOT survive
            acc.bump();
            return child == null ? acc.count : child.spin(acc);
        }
    }

    // ---------------------------------------------------------------------
    // Entries
    // ---------------------------------------------------------------------

    public static int main_quiet(String[] args) {
        QExpr e = new QNeg(new QNeg(new QLeaf(7)));
        return e.qwalk();
    }

    public static int main_walk_neg(String[] args) {
        Expr e = new Neg(new Neg(new Neg(new Leaf(1))));
        return e.walk(new Acc());
    }

    public static int main_walk_mixed(String[] args) {
        Expr e = new Add(new Neg(new Leaf(1)), new Add(new Leaf(2), new Neg(new Leaf(3))));
        return e.walk(new Acc());
    }

    public static int main_spin(String[] args) {
        Spin s = new Spin(new Spin(null));
        return s.spin(new Acc());    // diverges: grow keeps the chain alive
    }
}
