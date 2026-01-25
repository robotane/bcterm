package fr.univreunion.bcterm.examples;

/**
 * Minimal fixture for the CeTA certification path ({@link
 * fr.univreunion.bcterm.solver.CetaProver}). A plain bounded down-counter: the
 * path-length ITS is a single multi-block loop whose lexicographic-linear (ADFG)
 * ranking the CPF exporter encodes, so RaTI's TERMINATES is formally re-checkable
 * by CeTA end-to-end.
 */
public final class CertDemo {

    private CertDemo() {}

    /** {@code i} strictly decreases and is bounded below by the guard — terminates. */
    public static void countdown(int i) {
        while (i > 0) {
            i = i - 1;
        }
    }
}
