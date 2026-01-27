package fr.univreunion.bcterm.its;

/**
 * The four variable-name prefixes of the integer transition system. A transition
 * relates a pre-state (inputs) to a post-state (outputs) over the method's locals
 * and operand stack, so every ITS variable is one of:
 * {@code LIk} (input local), {@code SIk} (input stack), {@code LOk} (output local),
 * {@code SOk} (output stack), with {@code k} the slot/stack index.
 *
 * <p>These prefixes <em>are</em> the emitted variable names (KoAT and CPF), hence
 * part of the on-the-wire contract with the external backends — the RaTI / cTI /
 * iRankFinder parsers and CeTA's CPF reader. Their string values must not change.
 *
 * <p>Kept as named constants rather than an enum on purpose: the exporters
 * ({@code PolyToClp}, {@code ItsConstraints}) take the prefixes as plain
 * {@code String} parameters and concatenate the index ({@code IN_LOC + k}).
 * Constants give a single source of truth for the literals without touching those
 * signatures and without altering any emitted string.
 */
public final class ItsVars {

    private ItsVars() {}

    /** Prefix of an input (pre-state) local variable {@code li_k}. */
    public static final String IN_LOC = "LI";
    /** Prefix of an input (pre-state) stack variable {@code si_k}. */
    public static final String IN_STK = "SI";
    /** Prefix of an output (post-state) local variable {@code lo_k}. */
    public static final String OUT_LOC = "LO";
    /** Prefix of an output (post-state) stack variable {@code so_k}. */
    public static final String OUT_STK = "SO";

    /** True iff {@code v} names a pre-state (input) variable. */
    public static boolean isInput(String v) {
        return v.startsWith(IN_LOC) || v.startsWith(IN_STK);
    }
}
