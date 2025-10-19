package fr.univreunion.bcterm.examples.hotmoka;

/**
 * API-free skeleton of Hotmoka's {@code SimplePonzi} (Fausto Spoto), for BCTerm.
 * The original keeps only the <em>current</em> investor (no list), so {@code invest}
 * is straight-line: no loop, no recursion. Takamaka API removed; {@code BigInteger}
 * → {@code int}; the {@code 11/10} minimum-investment ratio kept as integer arithmetic.
 *
 * <p>Expected cost: {@code O(1)} — there is nothing to iterate.
 */
public class SimplePonzi {

    /** A payable contract: the previous investor that gets paid back. */
    static class Investor {
        void receive(int amount) { }
    }

    private Investor currentInvestor;
    private int currentInvestment;

    /** invest: pay the previous investor, then record the new current one. */
    void invest(Investor caller, int amount) {
        int minimumInvestment = currentInvestment * 11 / 10;   // 10% greater than current
        if (amount > minimumInvestment) {                      // require(...)
            if (currentInvestor != null) {
                currentInvestor.receive(amount);
            }
            currentInvestor = caller;
            currentInvestment = amount;
        }
    }
}
