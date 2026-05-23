/**
 * Static analyses underpinning the path-length termination proof. This package is
 * organised in <b>two deliberate layers</b> — knowing which is which matters when
 * reading or extending the code.
 *
 * <h2>Layer 1 — paper-faithful denotational references (validated, not wired)</h2>
 * Literal transcriptions of the published abstract semantics, each pinned to its
 * paper's worked example by a dedicated test, so the article's results are
 * reproduced exactly:
 * <ul>
 *   <li>{@code sharing.SharingDenotation} / {@code sharing.SharingDomain} —
 *       pair-sharing, Secci &amp; Spoto, SAS 2005 ({@code ExampleSecciSpotoTest}).</li>
 *   <li>{@code cyclicity.CyclicityDenotation} / {@code cyclicity.CyclicityDomain} —
 *       cyclicity, Rossignoli &amp; Spoto, VMCAI 2006
 *       ({@code ExampleRossignoliSpotoTest}).</li>
 *   <li>{@code aliasing.AliasingAnalysis} + the {@code aliasing.ACG*} /
 *       {@code aliasing.arcs.*} abstract-constraint graph — definite aliasing,
 *       Nikoli&#x107; &amp; Spoto, ICTAC 2012 ({@code ExampleNikolicSpotoTest}).</li>
 * </ul>
 * These consume the papers' structured small-step semantics, not raw JVM bytecode,
 * so they are <em>not</em> on the export path; they exist as an executable,
 * test-checked statement of "what the abstract domain should compute".
 *
 * <h2>Layer 2 — the live bytecode engine (drives the export)</h2>
 * The CLP(PL)/ITS export (see {@code clp.PolyClpRelationBuilder}) is actually fed
 * by the {@code Bytecode*Analysis} dataflow solvers, which run the same domains
 * directly over a real method's {@code program.CFG}:
 * <ul>
 *   <li>{@code sharing.BytecodeSharingAnalysis} (pinned to the Layer-1 closures by
 *       {@code BytecodeSharingFaithfulnessTest}),</li>
 *   <li>{@code cyclicity.BytecodeCyclicityAnalysis} — the one live solver that
 *       reuses its Layer-1 twin as a library: it applies the faithful
 *       {@code CyclicityDenotation.nce*} transfer functions directly (plus the
 *       interprocedural {@code cyclicity.CyclicityEffects} summary),</li>
 *   <li>{@code aliasing.BytecodeAliasingAnalysis} (pinned to the Layer-1 ICTAC
 *       closures by {@code BytecodeAliasingFaithfulnessTest}); its definite-alias
 *       result is deliberately dropped at the path-length join — {@code al = null}
 *       — a <em>sound</em> weakening of Def 36 (fewer equalities = larger
 *       polyhedron): injecting the alias conjunct was measured to bloat the CLP
 *       with zero verdict gain, since value numbering and the polyhedral fixpoint
 *       already recover the equalities that matter,</li>
 *   <li>{@code typing.BytecodeTypeAnalysis}, {@code nullness.BytecodeNonNullAnalysis}.</li>
 * </ul>
 *
 * <h2>Path-length — the one shared layer</h2>
 * {@code pathlength} (Spoto, Mesnard &amp; Payet, TOPLAS 2010) has no twin: its
 * faithful denotation ({@code PathLengthDenotation}, {@code ExtendPL}) over the
 * Apron polyhedra ({@code PLPolyhedron}) <em>is</em> what the live builder runs
 * ({@code ExampleSpotoMesnardPayetTest}).
 *
 * <p>Open debt (not a correctness bug): the Layer-1 sharing and aliasing references
 * are paper-validated specs (each has its {@code Example*Test}) that the live engine
 * does not call — unlike cyclicity, whose live solver reuses its twin as a library.
 * Both live twins are now pinned faithful to the paper closures by their
 * {@code Bytecode*FaithfulnessTest}; the live aliasing result additionally goes
 * unused at the path-length join (a measured, sound choice, see above). Unifying or
 * retiring the duplicate references is future work; until then this note is the
 * contract for which class is authoritative on the export path.
 */
package fr.univreunion.bcterm.analysis;
