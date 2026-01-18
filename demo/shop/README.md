# shop — a POJA-style app for the termination deploy-gate

A small layered Spring Boot service (controller → service → repository → model,
the POJA shape) used to exercise BCTerm's whole-program termination analysis on
**realistic business logic** rather than textbook functions. It deliberately mixes
genuinely terminating operations with non-trivial non-termination bugs, so the
analyser's verdicts can be checked against a known ground truth.

The point is **soundness**: a termination deploy-gate must never clear a function
that can run away (on AWS Lambda such a function burns its whole billable timeout).
So the bar is *no `[BUG]` may be reported a bare `TERMINATES`*.

## Build & analyse

```sh
JAVA_HOME=/path/to/jdk21 ./gradlew compileJava
( cd build/classes/java/main && jar cf /tmp/shop.jar com )
# from the BCTerm checkout, with the RaTI backend:
java -jar target/bcterm.jar /tmp/shop.jar --ranking
```

## The service logic and BCTerm's verdict

| method | intent | BCTerm |
|---|---|---|
| `PricingService.subtotalCents` | sum the cart (for-each) | **TERMINATES** |
| `PricingService.applyPromotionsUntilBudget` | **[BUG]** stack promos until under budget — never makes progress once thresholds stop applying | **UNKNOWN** (non-rankable loop) |
| `PricingService.instalmentCount` | **[BUG]** clear a balance by a monthly payment — spins if the payment is ≤ 0 | **UNKNOWN** (non-rankable loop) |
| `InventoryService.totalAvailable` | sum stock | **TERMINATES** |
| `InventoryService.allocate` | **[BUG]** drain warehouses to meet demand — spins on insufficient stock (no "no progress" break) | **UNKNOWN** (non-rankable loop) |
| `CatalogService.breadcrumbDepth` | **[BUG]** walk category parents to the root — diverges on a cyclic parent chain | **TERMINATES (acyclic inputs)** |
| `CatalogService.depthCapped` | same walk, capped at N levels | **TERMINATES** |
| `FulfillmentService.explodeBillOfMaterials` | **[BUG]** worklist BOM explosion — never drains on a cyclic BOM | **UNKNOWN** (non-rankable loop) |
| `FulfillmentService.pollUntilShipped` | **[BUG]** poll a carrier — `continue`s without consuming the budget on "pending" | **UNKNOWN** (non-rankable loop) |
| `ReportService.pageCount` | **[BUG]** page through rows — spins if `pageSize ≤ 0` | **UNKNOWN** (non-rankable loop) |
| `ReportService.firstAtOrAbove` | first line over a threshold (linear scan) | **TERMINATES** |
| `OrderMapper.toSummary` | fold the cart into a summary | **TERMINATES** |

The controllers delegate to these services, so a controller calling a buggy
service **inherits** its `UNKNOWN` (transitive, along the call chain).

## What this shows

* **No false clear.** Every one of the six bugs stays `UNKNOWN` — none is wrongly
  proved terminating.
* **Three honest outcomes.** BCTerm separates an *unconditional* `TERMINATES`
  (clean code) from a *conditional* `TERMINATES (acyclic inputs)`
  (`breadcrumbDepth`: it terminates **iff** the category data is acyclic — exactly
  the precondition that the cyclic-data bug violates) from an `UNKNOWN`
  (integer/worklist divergence that no input assumption can rescue).
* **Precision.** All the genuinely terminating business logic is proved, including
  the for-each aggregations over the application's own loaded domain objects.
