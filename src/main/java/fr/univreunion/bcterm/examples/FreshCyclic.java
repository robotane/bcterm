package fr.univreunion.bcterm.examples;

/**
 * Audit residual U3: a method that builds a FRESH self-referential structure and returns it.
 * {@code makeSelfCyclic} reaches no parameter and no static, so the coarse return-cyclicity
 * summary (CyclicityEffects, which tracks reachability to caller params / statics) infers its
 * result ACYCLIC — missing the intrinsic cycle {@code n.next = n}. A caller that walks the
 * result then looks like it decreases a finite path length and is falsely proved terminating.
 *
 * <p>{@code walk} does NOT terminate ({@code n.next == n}, so {@code n} is never null), so the
 * sound verdict is UNKNOWN. A TERMINATES here is the U3 unsoundness.
 */
public class FreshCyclic {

    static final class Node {
        Node next;
    }

    static Node makeSelfCyclic() {
        Node n = new Node();
        n.next = n;          // intrinsic self-cycle on a fresh object
        return n;
    }

    static void walk() {
        Node n = makeSelfCyclic();
        while (n != null) {  // never false: n.next == n
            n = n.next;
        }
    }

    // --- precision guard: a fresh ACYCLIC structure must stay provably terminating ---

    static Node makeChain() {
        Node a = new Node();
        Node b = new Node();
        a.next = b;          // forward link between two DISTINCT fresh objects — not a cycle
        return a;
    }

    static void walkChain() {
        Node n = makeChain();
        while (n != null) {  // terminates: a -> b -> null
            n = n.next;
        }
    }

    // --- soundness guard for the whole-program acyclic-heap discharge ---
    // This SAME param-walk is provably terminating in ListWalkProbe (a program that
    // never builds a cycle), where the acyclic-heap flag discharges the input shape
    // to acyclic and the getfield decrease is strict. Here the program DOES build a
    // self-cycle (makeSelfCyclic), so the flag stays set: the parameter's shape is
    // unknown (a caller could pass the cyclic node), the decrease is non-strict and
    // the verdict must remain UNKNOWN. The discriminator is the program, not the loop.
    static void walkParam(Node p) {
        while (p != null) {
            p = p.next;
        }
    }
}
