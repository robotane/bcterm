package fr.univreunion.bcterm.examples;

public class TerminationCases {
    public TerminationCases next;
    public TerminationCases aux;

    public TerminationCases(TerminationCases next) {
        this.next = next;
    }

    public void walk() {
        TerminationCases cursor = this;
        while (cursor != null) {
            cursor = cursor.next;
        }
    }

    public void walkFromNext() {
        TerminationCases cursor = this.next;
        while (cursor != null) {
            cursor = cursor.next;
        }
    }

    public void chaseAuxThenNext() {
        TerminationCases cursor = this.aux;
        while (cursor != null) {
            cursor = cursor.next;
        }
    }

    public void skipWalk() {
        TerminationCases cursor = this;
        while (cursor != null) {
            cursor = cursor.next;
            if (cursor != null) {
                cursor = cursor.next;
            }
        }
    }

    public void appendFresh() {
        TerminationCases cursor = this;
        while (cursor.next != null) {
            cursor = cursor.next;
        }
        cursor.next = new TerminationCases(null);
    }

    public void copyUntilNull(TerminationCases out) {
        TerminationCases cursor = this;
        while (cursor != null) {
            out.next = new TerminationCases(null);
            out = out.next;
            cursor = cursor.next;
        }
    }

    public static void main_term_single(String[] args) {
        TerminationCases a = new TerminationCases(null);
        a.walk();
    }

    public static void main_term_chain(String[] args) {
        TerminationCases a = new TerminationCases(
                new TerminationCases(new TerminationCases(null)));
        a.walk();
    }

    public static void main_term_walk_from_next(String[] args) {
        TerminationCases a = new TerminationCases(
                new TerminationCases(new TerminationCases(null)));
        a.walkFromNext();
    }

    public static void main_term_skip(String[] args) {
        TerminationCases a = new TerminationCases(
                new TerminationCases(new TerminationCases(new TerminationCases(null))));
        a.skipWalk();
    }

    public static void main_term_append_fresh(String[] args) {
        TerminationCases a = new TerminationCases(
                new TerminationCases(new TerminationCases(null)));
        a.appendFresh();
    }

    public static void main_term_copy_until_null(String[] args) {
        TerminationCases src = new TerminationCases(
                new TerminationCases(new TerminationCases(null)));
        TerminationCases out = new TerminationCases(null);
        src.copyUntilNull(out);
    }

    public static void main_term_chase_aux_acyclic(String[] args) {
        TerminationCases a = new TerminationCases(null);
        a.aux = new TerminationCases(new TerminationCases(null));
        a.chaseAuxThenNext();
    }

    public static void main_term_chase_aux_acyclic_via_alias(String[] args) {
        TerminationCases a = new TerminationCases(null);
        TerminationCases alias = a;
        alias.aux = new TerminationCases(new TerminationCases(null));
        a.chaseAuxThenNext();
    }

    public static void main_term_chase_aux_from_next(String[] args) {
        TerminationCases a = new TerminationCases(
                new TerminationCases(new TerminationCases(null)));
        a.aux = a.next;
        a.chaseAuxThenNext();
    }

    public static void main_term_replace_next_acyclic(String[] args) {
        TerminationCases a = new TerminationCases(null);
        a.next = new TerminationCases(new TerminationCases(null));
        a.walk();
    }

    public static void main_term_chase_aux_shared_tail(String[] args) {
        TerminationCases tail = new TerminationCases(new TerminationCases(null));
        TerminationCases a = new TerminationCases(tail);
        TerminationCases b = a;
        b.aux = tail;
        a.chaseAuxThenNext();
    }

    public static void main_unknown_self_cycle(String[] args) {
        TerminationCases a = new TerminationCases(null);
        a.next = a;
        a.walk();
    }

    public static void main_unknown_two_cycle(String[] args) {
        TerminationCases a = new TerminationCases(null);
        TerminationCases b = new TerminationCases(a);
        a.next = b;
        a.walk();
    }

    public static void main_unknown_cycle_behind_next(String[] args) {
        TerminationCases a = new TerminationCases(null);
        TerminationCases b = new TerminationCases(a);
        a.next = b;
        b.walkFromNext();
    }

    public static void main_unknown_aux_cycle(String[] args) {
        TerminationCases a = new TerminationCases(null);
        TerminationCases b = new TerminationCases(null);
        b.next = b;
        a.aux = b;
        a.chaseAuxThenNext();
    }

    public static void main_unknown_copy_with_cyclic_source(String[] args) {
        TerminationCases src = new TerminationCases(null);
        TerminationCases out = new TerminationCases(null);
        src.next = src;
        src.copyUntilNull(out);
    }

    public static void main_unknown_alias_aux_cycle(String[] args) {
        TerminationCases a = new TerminationCases(null);
        TerminationCases alias = a;
        TerminationCases b = new TerminationCases(null);
        b.next = b;
        alias.aux = b;
        a.chaseAuxThenNext();
    }

    public static void main_unknown_aux_to_two_cycle(String[] args) {
        TerminationCases a = new TerminationCases(null);
        TerminationCases b = new TerminationCases(null);
        TerminationCases c = new TerminationCases(b);
        b.next = c;
        a.aux = b;
        a.chaseAuxThenNext();
    }

    public static void main_unknown_replace_next_cycle_via_alias(String[] args) {
        TerminationCases a = new TerminationCases(null);
        TerminationCases alias = a;
        alias.next = a;
        a.walk();
    }

    // ----------------------------------------------------------------------
    // Robustness entry points (stress the polyhedral builder: putfield growth
    // inside a loop, non-self cycles, two-phase build-then-traverse).
    // ----------------------------------------------------------------------

    public static void main_term_copy_single(String[] args) {
        TerminationCases src = new TerminationCases(null);
        TerminationCases out = new TerminationCases(null);
        src.copyUntilNull(out);
    }

    public static void main_term_skip_long(String[] args) {
        TerminationCases a = new TerminationCases(new TerminationCases(
                new TerminationCases(new TerminationCases(new TerminationCases(null)))));
        a.skipWalk();
    }

    public static void main_term_append_then_walk(String[] args) {
        TerminationCases a = new TerminationCases(new TerminationCases(null));
        a.appendFresh();
        a.walk();
    }

    public static void main_unknown_copy_two_cycle_source(String[] args) {
        TerminationCases a = new TerminationCases(null);
        TerminationCases b = new TerminationCases(a);
        a.next = b;
        TerminationCases out = new TerminationCases(null);
        a.copyUntilNull(out);
    }

    public static void main_unknown_skip_self_cycle(String[] args) {
        TerminationCases a = new TerminationCases(null);
        a.next = a;
        a.skipWalk();
    }

    public static void main_unknown_append_to_cycle(String[] args) {
        TerminationCases a = new TerminationCases(null);
        a.next = a;
        a.appendFresh();
    }
}
