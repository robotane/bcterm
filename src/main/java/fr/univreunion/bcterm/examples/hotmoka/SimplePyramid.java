package fr.univreunion.bcterm.examples.hotmoka;

/**
 * API-free skeleton of Hotmoka's {@code SimplePyramid} (Fausto Spoto), for BCTerm.
 * When a layer fills, {@code invest} runs three list passes over the investors:
 * skip {@code previousLayerSize-1}, pay {@code previousLayerSize}, then
 * {@code forEach} all. Modelled as explicit linked-list loops; {@code BigInteger}
 * → {@code int}; iterators → {@code while (node != null) node = node.next}.
 *
 * <p>The three passes are each bounded by the investor-list length — cost
 * {@code O(len(investors))}.
 */
public class SimplePyramid {

    static class Node {
        Node next;
        void receive(int amount) { }
    }

    private Node investors;
    private int size;
    private int previousLayerSize = 1;

    private static final int MINIMUM_INVESTMENT = 10000;

    /** invest: append the investor; when the layer fills, pay out and spread the rest. */
    void invest(int amount) {
        if (amount >= MINIMUM_INVESTMENT) {            // require(...)
            Node me = new Node();
            me.next = investors;
            investors = me;
            size = size + 1;

            if (size == previousLayerSize * 4 - 1) {
                Node it = investors;
                // skip previousLayerSize - 1 investors
                for (int i = 1; i <= previousLayerSize - 1 && it != null; i++) {
                    it = it.next;
                }
                // pay the next previousLayerSize investors
                for (int i = 1; i <= previousLayerSize && it != null; i++) {
                    it.receive(MINIMUM_INVESTMENT);
                    it = it.next;
                }
                // spread the remaining money among all participants
                int eachInvestorGets = amount / size;
                Node p = investors;
                while (p != null) {                    // investors.forEach(...)
                    p.receive(eachInvestorGets);
                    p = p.next;
                }
                previousLayerSize = previousLayerSize * 2;
            }
        }
    }
}
