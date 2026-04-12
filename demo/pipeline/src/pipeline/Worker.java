package pipeline;

/**
 * Drains a queue of pending items. Contains the demo's genuine, provable bug.
 */
public final class Worker {

    private final String name;

    public Worker(String name) {
        this.name = name;
    }

    /**
     * REAL BUG: the loop waits for {@code pending} to reach zero but the body never decrements
     * it, so for any {@code pending > 0} the worker spins forever. The analyser exhibits the
     * recurrent set {@code pending > 0} and PROVES a non-terminating run — reported NEVER, and
     * this method "introduces" the divergence (it owns the diverging loop). This is what the
     * report is for: not a maybe, a proof that the code as written cannot make progress.
     */
    void drain(int pending) {
        while (pending > 0) {
            // forgotten: pending = pending - 1;
        }
    }

    /**
     * Starts the worker with at least one queued item, so it unconditionally reaches
     * {@link #drain}'s divergence — reported NEVER, "inherits from drain".
     */
    void run() {
        drain(1);
    }
}
