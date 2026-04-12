# pipeline — a witness program for the BCTerm termination report

A small multi-class job-processing engine (6 classes) written so that each method lands in a
distinct cell of the analyser's taxonomy, including two genuine latent bugs. It is deliberately
more than a toy: real call graphs across classes, an instance-method backoff, a recursive data
structure, and an interprocedural non-termination that propagates up to `main`.

## Build

```bash
bash demo/pipeline/build.sh          # → demo/pipeline/pipeline.jar (Main-Class pipeline.Pipeline)
```

The sources are compiled to Java 11 bytecode (the BCTerm class loader reads up to major 55).

## Analyse

```bash
LD_LIBRARY_PATH=solvers/rati/lib java -Dbcterm.report=true \
    -jar target/bcterm.jar demo/pipeline/pipeline.jar --ranking --complexity
```

Add `-Dbcterm.reportJson=true` for the machine-readable form. `--complexity` is required for the
numeric closed-world tier (KoAT): without it `backoff` is honestly reported `MIGHT_NOT` instead of
`CLOSED_WORLD`, because the call-site hull that discharges it is only computed on that path.

## What each method witnesses

| Method | Bucket | Why it is interesting |
|---|---|---|
| `MathUtil.checksum` | terminates `[O(n)]` | bounded `for` loop, unconditional for every `int` |
| `MathUtil.clamp` | terminates `[O(1)]` | straight-line, the acyclic-skip case |
| `RetryPolicy.backoff` | **terminates only as called here** | diverges for `step <= 0`; the call sites pin the numeric hull, rendered as an **exploitable per-variable box** `step >= 1, step <= 8, remaining >= 64, remaining <= 100` |
| `Task.totalCost` | **terminates only as called here** | recursion over `next`; terminates iff the receiver is acyclic → `requires this acyclic` |
| `Scheduler.settleRounds` | might not terminate `[own loop]` | Collatz/hailstone — unprovable, never faked |
| `Scheduler.schedule` | might not terminate | inherits the doubt: `calls settleRounds, which might not terminate` |
| `Worker.drain` | **non-terminating, proven** `[introduces]` | the bug: waits on a counter it never decrements — proven recurrent set |
| `Worker.run` | non-terminating, proven | `inherits from drain` |
| `Pipeline.main` | non-terminating, proven | `inherits from run` → whole-program verdict `HAS A NON-TERMINATING RUN` |

## The two latent bugs the report surfaces

1. **`Worker.drain`** — a spin loop that forgets to decrement its counter. The report does not
   guess: it *proves* the non-terminating run and points at the exact method (`[introduces]`),
   then traces the divergence up through `run` to `main`.
2. **`RetryPolicy.backoff`** — no guard on `step`. The method is safe *only because* every current
   caller happens to pass a positive step. The `terminates only as called here` line is that
   implicit contract made explicit: if `backoff` is ever exposed or called with `step <= 0`, it
   hangs. The per-variable box tells a reviewer exactly which precondition to assert.
