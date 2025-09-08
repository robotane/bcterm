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
| 2 | 7 | `Sharing.main_expand_self` — `sh1.expand(sh1.next)`, sharing | main `[inherits]`, expand `[introduces]` | all terminate | ❌ |
| 3 | 7–8 | `Sharing.main_cycle` — `sh1.next.next.next = sh1`, cyclic | main `[inherits]`, expand `[introduces]`, `<init>` terminates | **identical** | ✅ |
| 4 | 8–9 | `ListEx.main` (Fig 2) — recursive list methods, cyclic arg | all terminate | append/iter/reverse/reverseAcc `[introduces]`, main `[inherits]`; `<init>`, alternate terminate | ⚠️ |
| 5 | 9 | `Exc.main` (Fig 3) — integer loop with try/catch | terminates | — | ⛔ |
| 6 | 10 | `Init`/`A` — library mode | m/n `[inherits]`, `A.<init>`/`A.<clinit>` `[introduces]` | — | ⛔ |
| 7 | 11 | `Init.main` — `new Init().m(); new Init().n();` | n terminates; m/main `[inherits]`, `A.<init>`/`A.<clinit>` `[introduces]` | — | ⛔ |
| 8 | 11–12 | `Virtual.main` (Fig 5) — dynamic dispatch over a tree | Div.height `[introduces]`, Internal/Virtual.main `[inherits]` | — | ⛔ |

## Exact reproductions (1 and 3)

These are the core path-length + cyclicity examples and reproduce verbatim
(modulo the entry being named `main_term`/`main_cycle` rather than `main`, and
`String[]` vs `java.lang.String[]`):

```
# Example 1 — Sharing.main_term
All calls to these methods terminate:
  public static Sharing.main_term(String[]):void
  public Sharing.<init>(Sharing)
  public Sharing.expand(Sharing):void

# Example 3 — Sharing.main_cycle
All calls to these methods terminate:
  public Sharing.<init>(Sharing)
Some calls to these methods might not terminate:
  public static Sharing.main_cycle(String[]):void  [inherits]
  public Sharing.expand(Sharing):void              [introduces]
```

The classification is context-sensitive: `expand` is the same method in both
runs but is reported as terminating under `main_term` (called on disjoint
acyclic lists) and as introducing non-termination under `main_cycle` (the
argument is cyclic). This is computed by reachability from the entry's CLP
predicate through the exported call graph, so the actual specialised call
context decides the bucket.

## Gaps surfaced by the comparison

- **Example 2 — unsound (`❌`).** `sh1.expand(sh1.next)` does not terminate
  (the destructive update `other.next = new …` keeps extending the very list
  `cursor` walks, because `other` *shares* with `this`). cTI proves
  `m_main_expand_self` terminating (`COND=1`) because expand is specialised
  only on **cyclicity** (`__nc_…` contexts), not on **sharing**: with both
  arguments acyclic we pick the optimistic strict-decrease context. Closing this
  needs sharing to participate in context specialisation (or a worst-case
  may-share default at method entry), which would in turn cost precision on
  Example 1. This is the paper's motivating reason for a *sharing analysis*
  feeding path-length, and it is the most important gap to close next.

- **Example 4 — imprecise but sound (`⚠️`).** All `ListEx` methods terminate in
  the paper. We prove `alternate` (recursive) and `<init>`, but report
  `append`, `iter`, `reverse`, `reverseAcc` as introducing non-termination.
  These recurse on `this.tail`; their proof needs the receiver's path length to
  strictly decrease across the *recursive* call, which our delegation-based call
  encoding does not always expose (the Def 51 polyhedral callee summary would).
  Sound: `[introduces]` over-approximates a terminating method.

- **Examples 5–8 — out of the analysed subset (`⛔`).** Our reduced pipeline
  deliberately omits the bytecodes/semantics these rely on: exception handlers
  (Ex 5), class-/instance-initialisation triggering and *library mode* (Ex 6–7),
  and full virtual-dispatch resolution via class analysis (Ex 8). They are
  reproduced here only as documentation targets, not as runnable comparisons.
