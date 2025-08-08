# BCTerm

A Java bytecode termination analyser based on the path-length abstract domain.
BCTerm builds a CLP(PL) program from a Java `.class` file — if that CLP program
terminates, the original bytecode terminates (Spoto, Mesnard, Payet, *A
Termination Analyser for Java Bytecode Based on Path-Length*, TOPLAS 2010).

> **Status — paper-faithful rewrite in progress.** This branch (`paper-faithful`)
> is a ground-up rewrite of BCTerm where every analysis is implemented one-to-one
> with its reference paper, with class- and method-level annotations citing the
> originating definition. The legacy operational pipeline has been archived in
> `attic/`. The skeleton compiles (`mvn clean compile`) but no analysis is yet
> functional — see [Phase plan](#phase-plan) below.

## Reference papers

The pipeline composes four inter-dependent abstract analyses; each lives in its
own subpackage under `analysis/`. PDFs are in `docs/references/`.

| Stage        | Paper                                                                                            | Package                  |
|--------------|--------------------------------------------------------------------------------------------------|--------------------------|
| Sharing      | Secci & Spoto, *Pair-Sharing Analysis of Object-Oriented Programs* (SAS 2005)                    | `analysis/sharing/`      |
| Cyclicity    | Rossignoli & Spoto, *Detecting Non-cyclicity by Abstract Compilation into Boolean Functions* (VMCAI 2006) | `analysis/cyclicity/`    |
| Aliasing     | Nikolić & Spoto, *Definite Expression Aliasing Analysis for Java Bytecode* (ICTAC 2012)          | `analysis/aliasing/`     |
| Path-length  | Spoto, Mesnard & Payet, *A Termination Analyser for Java Bytecode Based on Path-Length* (TOPLAS 2010) | `analysis/pathlength/`   |
| CLP compile  | TOPLAS 2010 §7 (Def 53 — six clause families incl. divergent calls)                              | `clp/`                   |

## Project structure

```
src/main/java/fr/univreunion/bcterm/
  Main.java                pipeline entry point (Phase 0: import + dump)
  bytecode/                pure-data bytecode instructions (no operational apply)
  loader/                  ClassFileImporter: .class → BCTerm Program
  program/                 Program, Method, CFG, BasicBlock, TypeEnvironment
                           (Def 2 of Nikolić-Spoto 2012)
  denotational/            DenotationalDomain<D>, AbstractDenotation<D>,
                           Interpretation<D>, InterpretationFixpoint<D>,
                           BlockDenotation<D>
  analysis/
    sharing/               Sh, SVtau, SharingDomain, SharingDenotation     (Phase 1)
    cyclicity/             NC, CyclicityDomain, CyclicityDenotation         (Phase 2)
    aliasing/              Abstract Constraint Graph + 20 rule arcs         (Phase 3)
    pathlength/            PLPolyhedron, Unchanged, *PL (Def 43-44)         (Phase 4)
    typing/                TypeAnalysis (kept; lightly adjusted Phase 1+)
  clp/                     ClpPlExporter, ClpPlClause, ClpPlRelationBuilder (Phase 5)
  solver/                  BinTermProver, SwiPlProver, cTI bridge (kept)
  examples/                5 paper-aligned source examples (Sharing, LinkedList,
                           AliasingCall, AliasingSharingCall, ListFig2)
  util/                    Logger only (Constants/GenerationOptions archived)

attic/                     pre-rewrite operational pipeline — reference only,
                           never imported by `src/`. Will be removed once Phase 6
                           lands.
solvers/cti/               cTI submodule (FredMesnard/cTI, Termination Competition
                           winner 2022-2023).
docs/references/           PDFs of the four reference papers.
```

Every class in the new code is annotated with the originating definition,
e.g. `/** Def 18 of Secci & Spoto SAS 2005, p.9. */`.

## Phase plan

| Phase | Duration  | Content                                                                    |
|-------|-----------|----------------------------------------------------------------------------|
| **0** | 3-4 d     | Branch + archive legacy + denotational skeleton + stub analyses. **Done.** |
| 1     | ~5 d      | Sharing, faithful to Secci-Spoto 2005 — Example 29.                        |
| 2     | ~5 d      | Cyclicity, faithful to Rossignoli-Spoto 2006 — Example 11. Resolves the    |
|       |           | `main_cycle` unsoundness of the legacy pipeline.                           |
| 3     | ~10 d     | Aliasing ACG (chaotic iteration), Nikolić-Spoto 2012 — Example 4 / Fig 7.  |
| 4     | ~10 d     | Path-length with full `extend^PL` of Def 44, Spoto-Mesnard-Payet 2010 —    |
|       |           | Example 45. Requires Apron (see pom.xml comment).                          |
| 5     | ~3 d      | CLP(PL) compilation with **clauses #5 and #6** of Def 53; cTI roundtrip on |
|       |           | the 5 example `.class` files.                                              |
| 6     | ~3 d      | `Main.java` pipeline, inline docs, README final.                           |

## Build

```bash
mvn clean compile          # builds the skeleton — should pass with no warnings
                           # (Phase 0 has no working analyses)
```

Running `Main` against an example currently prints the imported `Program` and
no analyses are wired in:

```bash
mvn package
java -jar target/bcterm.jar path/to/Example.class
```

## What was dropped

Per the rewrite brief (no compromises with the legacy architecture):

- The concrete JVM simulator (`jvm/state/` — `JVMState`, `IntegerValue`,
  `LocationValue`, …) — orthogonal to the four papers; analyses operate purely
  abstractly via denotations on the bytecode CFG, with no concrete state on
  the side.
- The memory-graph DOT/PNG renderer — debugging tool unrelated to the analyses.
- The 185 legacy tests — they exercised the operational pipeline; Phase 1+
  rebuilds tests around the examples in each paper.
- The `*AnalysisEngine`, `*AbstractInterpreter`, `ControlFlowWorklistAnalyzer`,
  `ProgramSummaryAnalyzer`, `StackCallSummaryDomain` machinery — replaced by
  the denotational framework in `denotational/`.

All of the above are preserved under `attic/` for reference.

## References

- Secci, Spoto. *Pair-Sharing Analysis of Object-Oriented Programs.* SAS 2005.
- Rossignoli, Spoto. *Detecting Non-cyclicity by Abstract Compilation into Boolean Functions.* VMCAI 2006.
- Nikolić, Spoto. *Definite Expression Aliasing Analysis for Java Bytecode.* ICTAC 2012.
- Spoto, Mesnard, Payet. *A Termination Analyser for Java Bytecode Based on Path-Length.* TOPLAS 2010.
- Bagnara, Hill, Ricci, Zaffanella. *Precise Widening Operators for Convex Polyhedra.* Science of Computer Programming 2005.

## Contributors

- BAYE Serge Olivier ([John ROBOTANE](https://github.com/robotane)), Université de La Réunion
