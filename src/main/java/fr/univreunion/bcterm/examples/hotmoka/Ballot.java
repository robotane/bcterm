package fr.univreunion.bcterm.examples.hotmoka;

/**
 * API-free skeleton of the loop cores of Hotmoka's {@code Ballot} (Fausto Spoto),
 * for BCTerm. Keeps the two list-traversal algorithms; the {@code StorageMap}
 * lookups, voting bookkeeping and Takamaka API are dropped.
 *
 * <ul>
 *   <li>{@code computeFinalDelegate}: follow a delegation chain
 *       {@code while (from.delegate != null) from = from.delegate} — terminates only
 *       when the chain is acyclic (the original guards it with a seen-set;
 *       BCTerm proves termination from the path-length of an acyclic chain);</li>
 *   <li>{@code winnerName}: a single {@code proposals.forEach(...)} pass —
 *       cost {@code O(len(proposals))}.</li>
 * </ul>
 */
public class Ballot {

    /** A voting paper, linked to the paper it delegates to. */
    static class Paper {
        Paper delegate;     // the paper this one delegates to (null if none)
    }

    /** A proposal in the list, with its running vote count. */
    static class Proposal {
        Proposal next;
        int voteCount;
    }

    private Proposal proposals;

    /** Follow the delegation chain to its end (terminates for an acyclic chain). */
    Paper computeFinalDelegate(Paper start) {
        Paper from = start;
        while (from.delegate != null) {
            from = from.delegate;
        }
        return from;
    }

    /** winnerName: scan every proposal once, tracking the minimum vote count. */
    int winnerMinVotes() {
        int min = -1;
        Proposal p = proposals;
        while (p != null) {                 // proposals.forEach(...)
            if (min == -1 || p.voteCount < min) {
                min = p.voteCount;
            }
            p = p.next;
        }
        return min;
    }
}
