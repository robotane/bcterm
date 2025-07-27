package fr.univreunion.bcterm.solver;

/** Result returned by a CLP(PL) termination prover. */
public enum TerminationResult {
    /** The prover established that the program terminates. */
    TERMINATES,
    /** The prover could not conclude (may or may not terminate). */
    UNKNOWN,
    /** The prover binary/runtime was not found on this system. */
    NOT_AVAILABLE,
    /** The prover crashed or returned an unexpected result. */
    ERROR;

    public boolean isDefinitive() {
        return this == TERMINATES;
    }
}
