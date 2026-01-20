package fr.univreunion.bcterm.examples;

/**
 * Soundness probe for item 1b (open-world / local lambda). A {@code Runnable}
 * whose body is a non-terminating loop is created by {@code invokedynamic}
 * (LambdaMetafactory) and then invoked through the functional interface. The
 * lambda body {@code lambda$run$0} IS compiled into this class and analysable,
 * but the {@code r.run()} call site is currently linked to the open-world
 * {@code $Indy}/interface sink, not to that body — so BCTerm has no divergent
 * clause for it. If the tool reports TERMINATES here, the verdict is UNSOUND.
 */
public final class LambdaDiverge {

    /** Local lambda with a divergent body, invoked through Runnable.run(). */
    void go() {
        Runnable r = () -> {
            while (true) {
                // spin forever
            }
        };
        r.run();          // diverges: must NOT be proven TERMINATES
    }
}
