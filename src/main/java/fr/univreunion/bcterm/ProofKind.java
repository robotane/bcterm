package fr.univreunion.bcterm;

/**
 * Under what assumption a TERMINATES verdict holds — the three tiers answer DIFFERENT
 * questions, and merging them into a bare TERMINATES is a soundness hazard for an
 * exposed entry point (cf. closed_world_reporting_semantics):
 * <ul>
 *   <li>{@code UNCONDITIONAL} — tier 1, the default (worst-case) entry: terminates for
 *       EVERY input, safe to expose as an endpoint.</li>
 *   <li>{@code CLOSED_WORLD} — tier 2, the call-site-meet guaranteed context: terminates
 *       only because the in-program callers satisfy the meet (e.g. {@code gcd(48,36)}
 *       passes positive args). It is the whole-program result, NOT a guarantee for an
 *       arbitrary caller — a method whose open-world behaviour diverges (gcd on a
 *       negative arg, iter on a cyclic list) lands here. Reported "closed-world".</li>
 *   <li>{@code ACYCLIC_INPUTS} — tier 3, an acyclic-input specialisation: a speculative
 *       refinement, valid only where the data structure is acyclic. Reported
 *       "acyclic inputs".</li>
 * </ul>
 */
enum ProofKind { UNCONDITIONAL, CLOSED_WORLD, ACYCLIC_INPUTS }
