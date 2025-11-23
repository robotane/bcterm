package fr.univreunion.bcterm.examples;

/**
 * {@code synchronized} (monitorenter/monitorexit) coverage fixture. The monitor
 * opcodes were unmodelled, so any method with a synchronized block was flagged
 * UNSUPPORTED. They are now modelled as a pop of the lock reference (no
 * path-length effect); the implicit monitorexit on the exceptional path is wired
 * by the ordinary try/catch machinery.
 */
public final class SynchronizedTerm {

    private final Object lock = new Object();

    int guarded(int n) {
        synchronized (lock) {
            int r = n;
            while (r > 0) {
                r--;
            }
            return r;
        }
    }
}
