package fr.univreunion.bcterm.examples;

/**
 * Reference-identity comparison ({@code if_acmpeq} / {@code if_acmpne}) coverage
 * fixture. Comparing two object references (as opposed to a reference against
 * {@code null}, which compiles to {@code ifnull}/{@code ifnonnull}) emits
 * {@code if_acmp*}, which pops TWO reference operands. Before audit fix these
 * opcodes fell through to the "treated as GOTO" default, which added both CFG
 * edges WITHOUT modelling the two-operand pop → operand-stack desync. They are
 * now wired exactly like {@code if_icmpeq/ne} (stack-faithful pop-2, and the
 * equal edge soundly carries the path-length equality, since identity-equal
 * references denote the same object hence have equal path-length).
 */
public final class RefCmpLoop {

    static final class Node {
        Node next;
    }

    /**
     * Walk from {@code start} until the shared {@code sentinel} node is reached
     * (loop guard is a reference-identity compare → {@code if_acmpne}).
     * Terminates for an acyclic list ending at {@code sentinel}.
     */
    int walkToSentinel(Node start, Node sentinel) {
        int steps = 0;
        Node cur = start;
        while (cur != sentinel) {     // if_acmpeq/ne — two reference operands
            cur = cur.next;
            steps++;
        }
        return steps;
    }

    /**
     * Bounded down-counter with a reference-identity compare in the loop BODY.
     * Termination follows purely from {@code n} decreasing, independently of the
     * (untracked) reference comparison, so this is unconditionally provable —
     * the assertion target for the regression test.
     */
    int countWhileBounded(Object a, Object b, int n) {
        int r = 0;
        while (n > 0) {
            if (a == b) {             // if_acmpne — taken edge skips the increment
                r++;
            }
            n--;
        }
        return r;
    }
}
