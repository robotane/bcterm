package fr.univreunion.bcterm.examples;

import java.util.Iterator;
import java.util.List;

/**
 * POJA-style aggregation over the application's <em>own</em> domain objects — the
 * regression fixture for the JDK iterator summaries ({@code JdkSummaries} /
 * {@link fr.univreunion.bcterm.analysis.pathlength.PLPolyhedron#strictlyDecreasingReceiver()}).
 *
 * <p>A {@code for (X x : collection)} desugars to {@code Iterator.next()} on a
 * {@code java.util.Iterator}, whose bytecode is not loaded in a whole-jar run. The
 * summary models {@code next()} as strictly decreasing the iterator receiver's
 * path-length measure, so an iterator threaded through the loop becomes a ranking
 * function on its own. The body here calls the application's own (loaded) getters
 * ({@link LineItem#getAmountCents()} / {@link LineItem#getLabel()}); the cyclicity
 * analysis sees they mutate nothing, so the iterator's measure is preserved across
 * the body and the loop is proved terminating — the common POJA business pattern
 * {@code for (Order o : orders) total += o.getAmount();}.
 *
 * <p>{@link #spinHasNext} is the soundness counterpart: it polls {@code hasNext()}
 * but never advances, so no measure decreases and it must stay UNKNOWN.
 */
public class IteratorAggregation {

    /** An application domain object, loaded with the program (like a POJA entity). */
    public static final class LineItem {
        private final int amountCents;
        private final String label;
        public LineItem(int amountCents, String label) {
            this.amountCents = amountCents;
            this.label = label;
        }
        public int getAmountCents() { return amountCents; }
        public String getLabel() { return label; }
    }

    /** for-each calling the app's own loaded getter — TERMINATES. */
    public static int totalCents(List<LineItem> items) {
        int total = 0;
        for (LineItem li : items) total += li.getAmountCents();
        return total;
    }

    /** for-each calling an app getter plus the whitelisted JDK observer {@code length()} — TERMINATES. */
    public static int labelChars(List<LineItem> items) {
        int n = 0;
        for (LineItem li : items) n += li.getLabel().length();
        return n;
    }

    /** Sound negative: polls {@code hasNext()} but never advances — must stay UNKNOWN. */
    public static int spinHasNext(List<LineItem> items) {
        int k = 0;
        for (Iterator<LineItem> it = items.iterator(); it.hasNext(); ) k++;
        return k;
    }
}
