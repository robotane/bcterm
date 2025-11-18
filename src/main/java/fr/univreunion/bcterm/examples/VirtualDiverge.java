package fr.univreunion.bcterm.examples;

/**
 * Soundness fixture for virtual-dispatch (Class Hierarchy Analysis). A
 * {@code Shape[]} is walked calling the polymorphic {@code sides()}, which
 * dispatches at runtime to either {@link Quad#sides()} (terminates, returns a
 * constant) or {@link Bad#sides()} (DIVERGES — an unbounded increasing loop).
 *
 * <p>Because {@code total} may dispatch to the diverging {@code Bad.sides()}, it
 * does NOT terminate, so a sound analysis must report it UNKNOWN. Resolving the
 * virtual call to the single (abstract, body-less) declared {@code Shape.sides()}
 * — the pre-CHA behaviour — models the call as a terminating sink and would
 * unsoundly prove {@code total} terminating. CHA emits a divergent clause per
 * concrete override, so {@code Bad.sides()}'s divergence is kept.
 */
public final class VirtualDiverge {

    abstract static class Shape {
        abstract int sides();
    }

    static final class Quad extends Shape {
        @Override int sides() {
            return 4;
        }
    }

    static final class Bad extends Shape {
        @Override int sides() {
            int i = 1;
            while (i > 0) {
                i = i + 1;     // unbounded increasing counter — never terminates
            }
            return i;
        }
    }

    static int total(Shape[] shapes) {
        int t = 0;
        for (Shape s : shapes) {
            t += s.sides();
        }
        return t;
    }

    public static void main(String[] args) {
        total(new Shape[] { new Quad(), new Bad() });
    }
}
