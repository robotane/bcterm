# Reproducing the paper's example reports (TOPLAS 2010, §2, pp. 6–12)

This compares BCTerm's termination report (`TerminationReporter`, article §2 layout)
against the examples in Spoto–Mesnard–Payet, *A Termination Analyser for Java
Bytecode Based on Path-Length*, TOPLAS 2010, up to page 12.

The report bucket each method into **terminate**, **introduces** non-termination
(a loop in its own code), or **inherits** non-termination (it only calls a
diverging method) — exactly the three categories defined on p. 5.

Legend: ✅ exact match · ⚠️ sound but less precise · ❌ unsound · ⛔ out of the
analysed bytecode subset.

| # | Page | Example (entry) | Article verdicts | BCTerm | Status |
|---|------|-----------------|------------------|--------|--------|
| 1 | 6 | `Sharing.main_term` — `sh1.expand(sh2)`, disjoint acyclic | all terminate | all terminate | ✅ |
| 2 | 7 | `Sharing.main_expand_self` — `sh1.expand(sh1.next)`, sharing | main `[inherits]`, expand `[introduces]` | **identical** | ✅ |
| 3 | 7–8 | `Sharing.main_cycle` — `sh1.next.next.next = sh1`, cyclic | main `[inherits]`, expand `[introduces]`, `<init>` terminates | **identical** | ✅ |
| 4 | 8–9 | `ListEx.main` (Fig 2) — recursive list methods, cyclic arg | all terminate | `<init>`, alternate, iter, reverseAcc, append terminate; reverse `[introduces]`, main `[inherits]` | ⚠️ |
| 5 | 9 | `Exc.main` (Fig 3) — integer loop with try/catch | terminates | — | ⛔ |
| 6 | 10 | `Init`/`A` — library mode | m/n `[inherits]`, `A.<init>`/`A.<clinit>` `[introduces]` | — | ⛔ |
| 7 | 11 | `Init.main` — `new Init().m(); new Init().n();` | n terminates; m/main `[inherits]`, `A.<init>`/`A.<clinit>` `[introduces]` | — | ⛔ |
| 8 | 11–12 | `Virtual.main` (Fig 5) — dynamic dispatch over a tree | Div.height `[introduces]`, Internal/Virtual.main `[inherits]` | — | ⛔ |

## Exact reproductions (1, 2 and 3)

These are the core path-length examples and reproduce verbatim (modulo the entry
being named `main_term`/`main_expand_self`/`main_cycle` rather than `main`, and
`String[]` vs `java.lang.String[]`). Example 2's non-termination comes from
*sharing* (`other` aliases part of `this`), Example 3's from *cyclicity*; both
are now caught:

```
# Example 1 — Sharing.main_term  (disjoint acyclic args)
All calls to these methods terminate:
  public static Sharing.main_term(String[]):void
  public Sharing.<init>(Sharing)
  public Sharing.expand(Sharing):void

# Example 2 — Sharing.main_expand_self  (sh1.expand(sh1.next): other shares with this)
All calls to these methods terminate:
  public Sharing.<init>(Sharing)
Some calls to these methods might not terminate:
  public static Sharing.main_expand_self(String[]):void  [inherits]
  public Sharing.expand(Sharing):void                    [introduces]

# Example 3 — Sharing.main_cycle  (cyclic argument)
All calls to these methods terminate:
  public Sharing.<init>(Sharing)
Some calls to these methods might not terminate:
  public static Sharing.main_cycle(String[]):void  [inherits]
  public Sharing.expand(Sharing):void              [introduces]
```

Examples 1 and 2 share the *same* cyclicity context (`expand.__nc_l0_l1`) but
differ in the *sharing* context: `main_term` proves its two arguments disjoint
(`__sj_0_1`), so `expand` keeps the strict cursor decrease and terminates;
`main_expand_self` cannot, so `expand` is analysed with `this`/`other` possibly
sharing — the destructive `other.next = new …` then grows the list `cursor`
walks and termination is (correctly) not proved.

The classification is context-sensitive: `expand` is the same method in both
runs but is reported as terminating under `main_term` (called on disjoint
acyclic lists) and as introducing non-termination under `main_cycle` (the
argument is cyclic). This is computed by reachability from the entry's CLP
predicate through the exported call graph, so the actual specialised call
context decides the bucket.

## Gaps surfaced by the comparison

- **Example 2 — closed (`✅`).** Originally unsound: `sh1.expand(sh1.next)`
  diverges (the destructive `other.next = new …` extends the list `cursor`
  walks, since `other` shares with `this`), yet it was proved terminating
  because context specialisation keyed only on cyclicity. Fixed by adding a
  **sharing dimension** to the call context (`ClpPlContext` now records which
  callee input pairs the caller proves disjoint). The callee's entry sharing
  defaults to the sound worst case (all reference parameters may share) and is
  refined to disjoint only where the caller proves it — so Example 1 keeps full
  precision while Example 2 is correctly flagged.

- **Example 4 — mostly closed, one residual (`⚠️`).** All `ListEx` methods
  terminate in the paper. After adding the interprocedural cyclicity-effect
  summary (`CyclicityEffects`: which parameters a call may turn cyclic, and which
  parameters a return value reaches), we now prove `<init>`, `alternate`, `iter`,
  `reverseAcc` and `append` terminating — previously only `alternate`/`<init>`.
  The two enablers: (i) a call no longer marks acyclic arguments cyclic unless
  the callee actually writes into them, so `l1` stays acyclic across
  `l1.alternate(l2)`; (ii) a call's return value is acyclic when the arguments it
  reaches are, so `tail.reverse().append(…)` calls `append` on an acyclic
  receiver. A third enabler closes the remaining non-recursive return cases: a
  value-returning method now threads its result's path length as a trailing
  output `RET`, bound at each exit block to the returned value, so a caller that
  *traverses* a call's result can be ranked (see `ReturnValueCases.useGetTail`).
  The residual is `reverse`: it is *recursive and its result is traversed*
  (`tail.reverse().append(…)`).

  The **Def 50/51 polyhedral callee return summary** is now implemented
  (`clp/ReturnSummaries`): per `(method, context)` it computes the input→return
  path-length relation as a least fixpoint with widening (forward analysis of the
  body, `extend^PL` at calls), and `PolyClpRelationBuilder` injects
  `RET ≤ summary(actual inputs)` on the complete-call clause. This supplies the
  inductive bound cTI cannot derive across a recursive callee. It closes the
  general case of *traversing a recursive method's result when the result is an
  existing sub-structure* — e.g. `RecReturnTraversal.main_walk` (a `while` loop
  over the result of a recursive `drop()`) is now proved terminating, with the
  cyclic entry kept correctly unprovable; the summaries are exact there
  (`drop`: `RET ≤ len(this)`, `getTail`/`lastTail` likewise).

  The constructor heap-growth effect is now propagated (`ExtendPL` gained the
  MSA-out/MLA-out groups: a caller variable that is a definite alias of a
  *modified* callee parameter inherits that parameter's output length; the
  `new X(…); <init>` alias is found by value numbering threaded across
  single-predecessor edges, and `putfield` now identifies its receiver by the
  analysis's stack value names rather than positionally). So `new ListEx(head,
  tail)` correctly gets length `1 + len(tail)` and `append`'s **base case**
  derives `RET ≤ len(this) + len(other)`.

  `reverse` is nonetheless **still `[introduces]`**, and the residual is now
  pinned down precisely (by surgically editing `reverse`'s CLP and re-running cTI):

  - The recursion itself ranks fine — `b_reverse_3` establishes the spine decrease
    `SO0 ≤ LI0 − 1` and passes it to the recursive `b_reverse_4`. The blocker is
    that the post-call `_ft` tail calls `append`, whose termination cTI states
    *conditionally* (on its `this` being finite); imposed on `reverse`'s
    **unbounded recursive output `T1`** (the result of `tail.reverse()`), cTI
    cannot discharge it and collapses `reverse`'s term-condition to `0`.
  - Injecting the sound bound `T1 ≤ SI0` (reverse preserves path-length) makes cTI
    prove it — but that bound is **not derivable** by the faithful summary:
    `append`'s return path-length is not linearly bounded in the convex
    abstraction (`putfield` growth is sum-not-max, so the `head` payload
    accumulates down the recursion and widening sends `so0 → ⊤`).
  - The sound encoding decoupling (splitting `H :- recursion, _ft_tail` into
    `H :- recursion.` + `H :- _ft_tail.`) does **not** satisfy cTI either — the
    conditional term-condition of `append` still reaches the recursive predicate.
    Only *dropping* the tail (unsound) or injecting the underivable bound works.

  This is a limitation of the **prover**, not of our analysis/encoding. We use
  **cTI** (the `BinTermProver` class is a misnomer — it shells out to cTI in
  `solvers/cti/src`), whose *necessary-condition* method conflates the `append`
  SCC's condition into `reverse`'s. The paper uses **BinTerm** (binary unfoldings
  with per-SCC ranking), which proves `append` independently and would rank
  `reverse` — but BinTerm is not available to us. Raising cTI's precision
  (`nb_ite_clpn`, 4 → 200) does **not** help, confirming it is intrinsic to cTI's
  method rather than a tuning issue. So under cTI, `reverse` `[introduces]` is a
  sound over-approximation of a terminating method, attributable to the prover.

- **Examples 5–8 — out of the analysed subset (`⛔`).** Our reduced pipeline
  deliberately omits the bytecodes/semantics these rely on: exception handlers
  (Ex 5), class-/instance-initialisation triggering and *library mode* (Ex 6–7),
  and full virtual-dispatch resolution via class analysis (Ex 8). They are
  reproduced here only as documentation targets, not as runnable comparisons.
