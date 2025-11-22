package fr.univreunion.bcterm.examples;

/**
 * {@code switch} (tableswitch/lookupswitch) coverage fixture. A switch is a
 * multi-way branch that pops the int selector; before it was supported the
 * importer marked any method using it UNSUPPORTED (so UNKNOWN). It is now modelled
 * as a selector pop with one CFG edge per case label plus the default.
 */
public final class SwitchTerm {

    /** A switch over constants followed by a down-counter loop — terminates. */
    static int classify(int x) {
        int r;
        switch (x) {
            case 1:  r = 10; break;
            case 2:  r = 20; break;
            default: r = 0;
        }
        while (r > 0) {
            r--;
        }
        return r;
    }

    /** A switch one of whose cases diverges — must stay UNKNOWN (sound). */
    static void diverge(int x) {
        switch (x) {
            case 0:
                while (true) { }
            default:
                return;
        }
    }
}
