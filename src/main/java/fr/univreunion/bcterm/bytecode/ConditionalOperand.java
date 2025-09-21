package fr.univreunion.bcterm.bytecode;

/**
 * Operand kind for the conditional bytecodes {@code ifeq t} / {@code ifne t}.
 *
 * Nikolić &amp; Spoto ICTAC 2012, Def 1, p.77: "ifeq t and ifne t are used in
 * complementary pairs at a conditional branch", where {@code t} is either
 * {@code int} (compare top-of-stack with 0) or a reference type (compare with
 * {@code null}).
 *
 * Two operand kinds suffice for the paper-faithful subset; richer comparisons
 * are encoded with {@link IfCmpInstruction}.
 */
public enum ConditionalOperand {
    /** Top-of-stack is compared against the {@code null} reference. */
    NULL_REFERENCE,
    /** Top-of-stack is an {@code int} compared against 0. */
    INT_ZERO,
    /**
     * Top-of-stack is an {@code int} known to be strictly positive on this branch
     * ({@code > 0}, i.e. path-length {@code ≥ 1}). Carries the guard of a signed
     * compare-to-zero ({@code IFGT}/{@code IFLE}) onto the loop-continue edge so a
     * down-counter ({@code for (i = n; i > 0; i--)}) becomes rankable.
     */
    INT_POSITIVE
}
