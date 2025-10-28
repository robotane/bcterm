package fr.univreunion.bcterm.solver;

import fr.univreunion.bcterm.its.IntegerTransitionSystem;
import fr.univreunion.bcterm.ranking.FarkasRanking;

/**
 * In-house termination prover: synthesises a lexicographic linear ranking function
 * over the path-length {@link IntegerTransitionSystem} (Farkas/ADFG, see
 * {@link FarkasRanking}). It is the <em>local</em> counterpart of
 * {@link IRankFinderProver} — same algorithm class, but needs no external tool —
 * so the portfolio can lift cTI's ranking blind spots even without Docker.
 *
 * <p>Verdict: {@link TerminationResult#TERMINATES} when every reachable
 * non-trivial SCC is ranked; otherwise {@link TerminationResult#UNKNOWN}. Never
 * unsound — an unrankable or unmodelled loop yields UNKNOWN.
 */
public final class ItsRankingProver {

    public String name() { return "ranking"; }

    /**
     * @param its           the whole-program path-length ITS
     * @param entryLocation the method's entry location (e.g. its DEFAULT-context
     *                      start-block functor); {@code null} ⇒ UNKNOWN
     */
    public TerminationResult prove(IntegerTransitionSystem its, String entryLocation) {
        if (its == null || entryLocation == null) return TerminationResult.UNKNOWN;
        try {
            return FarkasRanking.prove(its, entryLocation) == FarkasRanking.Verdict.TERMINATES
                    ? TerminationResult.TERMINATES : TerminationResult.UNKNOWN;
        } catch (RuntimeException e) {
            System.err.println("[ranking] error: " + e.getMessage());
            return TerminationResult.UNKNOWN;
        }
    }
}
