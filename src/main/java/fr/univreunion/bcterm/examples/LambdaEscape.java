package fr.univreunion.bcterm.examples;

/**
 * Soundness probe for the escaped-lambda fallback (audit 1b). The divergent
 * closure is created in {@link #go()} but invoked in {@link #invoke}, where the
 * receiver is a plain parameter — the intra-procedural points-to cannot pin it to
 * a body. The sound CHA fallback (every registered {@code Runnable.run} closure)
 * must still give {@code invoke} a divergent edge, so it is NOT proven TERMINATES.
 */
public final class LambdaEscape {

    static void invoke(Runnable r) {
        r.run();          // receiver unknown here: must fall back to CHA over all run-lambdas
    }

    void go() {
        Runnable r = () -> {
            while (true) {
                // spin forever
            }
        };
        invoke(r);
    }
}
