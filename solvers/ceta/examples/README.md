# CeTA LTS termination certificate examples

Hand-built CPF 3.x certificates used to reverse-engineer and pin down the exact
proof structure the CPF exporter must generate. Validated against the CeTA 3.8
binary (`solvers/ceta/fetch.sh`):

| file | shape | expected |
|---|---|---|
| `reference_its.proof.xml` | the multi-loop ITS reference shipped in the CeTA source archive | CERTIFIED |
| `min_loop.proof.xml` | single self-loop `x≥1 ∧ x'=x−1`; the guard bounds the decreasing transition | CERTIFIED |
| `two_block_loop.proof.xml` | 2-block loop, **no invariant** — negative reference | **REJECTED** |
| `two_block_loop_inv.proof.xml` | the same 2-block loop **with invariants + impact** — the validated full recipe | CERTIFIED |

`two_block_loop.proof.xml` is intentionally REJECTED: it shows that a multi-block
loop (the bounding guard on a different transition than the decreasing one) cannot
be certified without an invariant — CeTA returns the counterexample `x = −1`.
`two_block_loop_inv.proof.xml` fixes it by injecting `x≥0@2, x≥1@3` via
`newInvariants` + an `<impact>` cover graph, which is the structure the exporter
generates for real (multi-block) path-length loops.

Re-check all: `for f in reference_its min_loop two_block_loop two_block_loop_inv; do
echo "$f:"; ./ceta examples/$f.proof.xml; done`
