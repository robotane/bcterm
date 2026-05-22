package fr.univreunion.bcterm.examples;

/**
 * Loops whose termination needs a multiphase / disjunctive argument, not a single
 * lexicographic ranking — probes whether the path-length abstraction preserves
 * enough arithmetic for RaTI to reach (and the CPF exporter to encode) those.
 */
public final class MultiphaseLoop {

    private MultiphaseLoop() {}

    /** Ben-Amram-Genaim two-phase loop: x grows while y>0, then falls once y&lt;0. */
    public static void twoPhase(int x, int y) {
        while (x > 0) {
            x = x + y;
            y = y - 1;
        }
    }

    /** Podelski-Rybalchenko disjunctive loop: no single/lex/MΦRF ranking. */
    public static void disjunctive(int x, int y) {
        while (x > 0 || y > 0) {
            if (x > 0) {
                x = x - 1;
            } else {
                y = y - 1;
            }
        }
    }
}
