# BCTerm

A Java bytecode termination analyser based on the path-length abstract domain.
BCTerm builds a CLP(PL) program from a Java `.class` file — if that program
terminates, the original bytecode terminates (Spoto, Mesnard, Payet, *A
Termination Analyser for Java Bytecode Based on Path-Length*, TOPLAS 2010).

The four abstract analyses (sharing, cyclicity, aliasing, path-length) are
implemented one-to-one with their reference papers, then compiled to a CLP(PL)
program (Def 53) and to an explicit **Integer Transition System (ITS)**. Several
termination backends consume these:

| Backend         | Input        | Role                                                        |
|-----------------|--------------|-------------------------------------------------------------|
| **RaTI**        | KoAT `.koat` | In-house prover: Farkas/ADFG lexicographic ranking (`TERMINATES`) **and** recurrent-set **non-termination** (`NONTERMINATES`). The primary backend. |
| **iRankFinder** | KoAT `.koat` | A second ranking engine (lexicographic / multiphase / bounded up-counters / multi-location cycles), tried after RaTI. |
| **cTI**         | CLP(PL) `.pl`| Paper-faithful backend (Mesnard-Payet); affine ranking. |
| **KoAT2**       | KoAT `.koat` | Worst-case **complexity bounds** (`O(n)`, `O(n^2)`, …) — a capability the others do not provide. |
| **CeTA**        | CPF `.xml`   | **Certifier** (Isabelle/HOL-verified, IsaFoR — not a prover): re-checks each RaTI `TERMINATES` certificate, turning the verdict from *trusted* into *machine-checked*. |

By default BCTerm runs **RaTI** (`--ranking`).
`--portfolio` widens to RaTI → iRankFinder → cTI, reporting a method as TERMINATES
as soon as a backend proves it. `--complexity` additionally runs KoAT2 on the same
ITS for a runtime bound; `--cross-check` cross-validates each TERMINATES verdict
across the backends; `--certify` re-checks each RaTI verdict with CeTA.

## Reference papers

PDFs are in `docs/references/`.

| Stage        | Paper                                                                                                     | Package               |
|--------------|----------------------------------------------------------------------------------------------------------|-----------------------|
| Sharing      | Secci & Spoto, *Pair-Sharing Analysis of Object-Oriented Programs* (SAS 2005)                             | `analysis/sharing/`   |
| Cyclicity    | Rossignoli & Spoto, *Detecting Non-cyclicity by Abstract Compilation into Boolean Functions* (VMCAI 2006)| `analysis/cyclicity/` |
| Aliasing     | Nikolić & Spoto, *Definite Expression Aliasing Analysis for Java Bytecode* (ICTAC 2012)                   | `analysis/aliasing/`  |
| Path-length  | Spoto, Mesnard & Payet, *A Termination Analyser for Java Bytecode Based on Path-Length* (TOPLAS 2010)     | `analysis/pathlength/`|
| CLP compile  | TOPLAS 2010 §7 (Def 53 — six clause families incl. divergent calls)                                       | `clp/`                |
| ITS / KoAT   | Integer transition-system pivot for iRankFinder / KoAT                                                    | `its/`                |

## Prerequisites

| Tool            | Needed for            | Notes                                                                 |
|-----------------|-----------------------|-----------------------------------------------------------------------|
| JDK 17+, Maven  | build & run           | compiles to Java 8 bytecode.                                          |
| Apron (native)  | path-length polyhedra | JNI libs shipped in `lib/`; pass `-Djava.library.path=lib`.          |
| SWI-Prolog (`swipl`) + cTI submodule | cTI backend | `git submodule update --init solvers/cti`.                |
| RaTI submodule (`solvers/rati`) | sound ranking + non-termination backend | `git submodule update --init solvers/rati && (cd solvers/rati && mvn -q package)`. |
| Docker + image  | iRankFinder backend   | build once (below); optional — cTI still works without it.           |
| KoAT2 binary    | complexity bounds     | `solvers/koat/fetch.sh` downloads the static binary; optional.      |
| CeTA binary     | `--certify`           | `solvers/ceta/fetch.sh` downloads the static IsaFoR/Isabelle binary; optional. |

```bash
# clone with submodules (or initialise them afterwards)
git submodule update --init --recursive
```

## Build

```bash
mvn clean package                      # compiles, runs tests, builds the jars below
mvn -DskipTests package                # build the jars without running tests
```

`package` produces the executable jar `target/bcterm.jar` — the full analyser
(`fr.univreunion.bcterm.Main`). The ranking backend is the standalone **RaTI**
prover, pinned as the `solvers/rati` git submodule and invoked as an external process
(see *Ranking backend (RaTI)* below) — initialise and build it with
`git submodule update --init solvers/rati && (cd solvers/rati && mvn -q package)`.

Build the iRankFinder image once (≈10 min; needed only for the iRankFinder /
portfolio backends):

```bash
docker build -t bcterm-irankfinder -f solvers/irankfinder.Dockerfile solvers/irankfinder
docker run --rm bcterm-irankfinder --help      # smoke test
```

Fetch the KoAT2 binary once (needed only for `--complexity`):

```bash
solvers/koat/fetch.sh                            # downloads the static binary
```

## Running an analysis

```
bcterm <Example.class> [method] [--ranking | --portfolio | --irankfinder | --cti] [--koat] [--complexity] [--cross-check] [--certify]
```

- omit `method` to analyse every method;
- `--ranking` (default) = RaTI only;
- `--portfolio` = RaTI, then iRankFinder, then cTI;
- `--irankfinder` = iRankFinder only; `--cti` = cTI only;
- `--koat` = also dump each method's KoAT-format ITS next to the `.class`;
- `--complexity` = also run KoAT2 for a worst-case runtime bound per method;
- `--cross-check` = cross-validate each verdict across the backends (read-only);
- `--certify` = formally re-check each RaTI verdict with CeTA (read-only).

Apron is a JNI library, so **every** run needs the native lib path:

```bash
LD_LIBRARY_PATH=lib java -Djava.library.path=lib -jar target/bcterm.jar <args>
```

For convenience, define a shell alias once:

```bash
alias bcterm='LD_LIBRARY_PATH=lib java -Djava.library.path=lib -jar target/bcterm.jar'
```

The example `.class` files are compiled to `target/classes/fr/univreunion/bcterm/examples/`.

### Examples to try

```bash
# Integer loops (counters, sub/div/shift/bitwise) — via the sound portfolio
bcterm target/classes/fr/univreunion/bcterm/examples/IntLoop.class

# Exceptions (try/catch, null-pointer pruning), Example 5 / Fig 3 of TOPLAS 2010
bcterm target/classes/fr/univreunion/bcterm/examples/Exc.class

# A single method
bcterm target/classes/fr/univreunion/bcterm/examples/Exc.class main_exc_var
```

### Ranking a constant-bounded increasing counter

`Exc.main_exc` is a constant-bounded *increasing* counter (`i += 2; i < 20`). The
portfolio ranks it with RaTI, which synthesises the bound `(17 - i)/2`:

```bash
bcterm target/classes/fr/univreunion/bcterm/examples/Exc.class main_exc
#   [BCTerm] main_exc(String[]):void : TERMINATES  (via RaTI)
```

### Complexity bounds (KoAT2)

`--complexity` runs KoAT2 on the same ITS to infer a worst-case runtime bound —
something cTI and iRankFinder do not do (they decide termination only):

```bash
# Doubly-nested counted loop → quadratic
bcterm target/classes/fr/univreunion/bcterm/examples/NumericLoops.class nested --complexity
#   [KoAT] nested(int,int):void : 2*Arg_0*Arg_1+2*Arg_1+5*Arg_0+3 {O(n^2)}

# Constant-bounded loops → O(1) with the exact step count; a diverging loop → Infinity
bcterm target/classes/fr/univreunion/bcterm/examples/IntLoop.class --complexity
#   [KoAT] main_count_down(String[]):void : 23 {O(1)}
#   [KoAT] main_count_sub_neg(String[]):void : Infinity
```

`Arg_i` are the method's path-length inputs. Note the call-havoc ITS model is
sound for termination but loses precision for complexity (a method whose loop
runs after a call can read `Infinity`).

### Formally certifying a verdict (CeTA)

`--certify` closes the trust gap on RaTI's `TERMINATES` answers. For each method
RaTI proves terminating, BCTerm exports the ranking certificate to **CPF** (the
termCOMP certification format) and runs **CeTA** — a certifier whose kernel is
proved correct in Isabelle/HOL — to re-check it. A `CERTIFIED` means the ITS is
*machine-checked* terminating; a `REJECTED` would flag a real soundness bug in the
exporter or ranking.

```bash
solvers/ceta/fetch.sh                            # one-time: download the CeTA binary
bcterm target/classes/fr/univreunion/bcterm/examples/CertDemo.class --certify
#   === Formal termination certification (RaTI -> CeTA) ===
#   [certify] countdown(int):void               -> CERTIFIED
#   -------------------------------------------------------------------------
#   [certify] audited 1 method(s); 1 proved terminating: CERTIFIED=1 REJECTED=0 not-exportable=0 other=0
#   [certify] OK: every termination verdict is formally machine-checked by CeTA.
```

**Scope.** CeTA certifies the ranking step — that the *given* integer transition
system terminates. The bytecode → path-length ITS abstraction (TOPLAS 2010) stays
trusted; `--certify` does not claim to certify it. A `not-exportable` method uses a
proof shape the CPF exporter does not yet emit (it is not a failure of the proof).

### Inspecting the generated artifacts

```bash
# CLP(PL) (always written next to the .class)
bcterm target/classes/fr/univreunion/bcterm/examples/Exc.class main_exc
cat target/classes/fr/univreunion/bcterm/examples/Exc.pl

# KoAT integer transition system (with --koat)
bcterm target/classes/fr/univreunion/bcterm/examples/Exc.class --irankfinder --koat
cat target/classes/fr/univreunion/bcterm/examples/Exc.koat.d/main_exc.koat

# Run iRankFinder by hand on a dumped .koat
docker run --rm -v "$PWD/target/classes/fr/univreunion/bcterm/examples/Exc.koat.d":/work \
    bcterm-irankfinder -f /work/main_exc.koat -t qnlrf_2 -i polyhedra
```

## Ranking backend (RaTI)

The `--ranking` / `--portfolio` backends use **RaTI**
(Ranking-based Termination Inference, <https://github.com/robotane/rati>), an
in-house **sound** prover. It is a standalone tool with no bytecode or path-length
coupling — it consumes a KoAT-format integer transition system and answers
`TERMINATES` (Farkas/ADFG lexicographic-ranking certificate), `NONTERMINATES`
(recurrent-set witness) or `UNKNOWN` — pinned here as the `solvers/rati` git
submodule and invoked as an external process by `solver/RatiProver` (the same
pattern as the cTI and iRankFinder backends). BCTerm writes one KoAT file per
method (and per acyclic-input context) via `KoatPrinter` and runs RaTI on it. Only
`TERMINATES` lifts to a program verdict (a sound over-approximation); RaTI's
`NONTERMINATES` is about the ITS as given — the path-length ITS over-approximates,
so it is **not** propagated to the program; it feeds `--cross-check`, which
cross-validates verdicts across the backends.

Run RaTI directly on any `.koat` (e.g. one dumped by `--koat`):

```bash
cd solvers/rati
LD_LIBRARY_PATH=lib java -Djava.library.path=lib -jar target/rati.jar <file.koat> [--entry F] [--quiet]
#   TERMINATES
#   certificate:
#     SCC [b_main_exc_3, … , b_main_exc_8]: lexicographic linear (ADFG, loop summary)
#       lexicographic component 1:
#         rho(b_main_exc_6) = -1/2*LI2 + 17/2          # the (17 - i)/2 bound on the up-counter
```

`--entry` overrides the start functor (default: the file's `(STARTTERM …)`);
`--quiet` suppresses the certificate. Exit code: `0` TERMINATES, `1` UNKNOWN,
`2` usage / I/O error, `3` NONTERMINATES (with a recurrent-set witness).

## Running the tests

```bash
mvn test                               # full suite (Apron path is set in pom.xml)
mvn -Dtest=ItsExportTest test          # ITS → KoAT → iRankFinder end-to-end
mvn -Dtest=ExcExportTest test          # exceptions + null-pointer pruning (cTI)
mvn -Dtest=IntLoopExportTest test      # integer-loop ranking (cTI)
```

Tests that need cTI or the iRankFinder image are skipped (not failed) when the
backend is absent.

## Project structure

```
src/main/java/fr/univreunion/bcterm/
  Main.java                pipeline entry point + backend selection
  bytecode/                pure-data bytecode instructions
  loader/                  ClassFileImporter: .class → BCTerm Program
  program/                 Program, Method, CFG, BasicBlock
  analysis/
    sharing/               Secci-Spoto SAS 2005
    cyclicity/             Rossignoli-Spoto VMCAI 2006
    aliasing/              Nikolić-Spoto ICTAC 2012
    nullness/              definite-non-null analysis (exception-edge pruning)
    pathlength/            PLPolyhedron + Def 36/37/43/44 denotations (Apron)
    typing/                per-slot reference/integer type oracle
  clp/                     CLP(PL) export (Def 53) + ITS export
                             ClpPlExporter / PolyClpRelationBuilder / PolyToClp
                             ItsExporter  (path-length → IntegerTransitionSystem)
                             ItsConstraints (Apron PLPolyhedron → ITS bridge)
  its/                     Integer Transition System pivot (no bytecode coupling)
                             IntegerTransitionSystem / ItsLocation / ItsTransition
                             ItsLinearConstraint / ItsLinearExpression
                             KoatPrinter (ITS → KoAT, fed to the external provers)
  solver/                  BinTermProver (cTI), IRankFinderProver (Docker),
                           RatiProver (RaTI ranking), KoatProver (complexity),
                           CetaProver (CPF export + CeTA certification),
                           TerminationReporter
  examples/                paper-aligned example sources

solvers/rati/              RaTI ranking prover submodule (robotane/rati) — the
                           standalone Farkas/ADFG engine, invoked by RatiProver
solvers/cti/               cTI submodule (FredMesnard/cTI)
solvers/irankfinder/       iRankFinder submodule (costa-group/iRankFinder)
solvers/irankfinder.Dockerfile   slim CLI-only iRankFinder image
solvers/koat/              KoAT2 static binary (fetch.sh) — complexity bounds
solvers/ceta/              CeTA certifier (fetch.sh) + CPF/LTS schemas — --certify
lib/                       Apron JNI native libraries
docs/references/           PDFs of the reference papers
```

## References

- Secci, Spoto. *Pair-Sharing Analysis of Object-Oriented Programs.* SAS 2005.
- Rossignoli, Spoto. *Detecting Non-cyclicity by Abstract Compilation into Boolean Functions.* VMCAI 2006.
- Nikolić, Spoto. *Definite Expression Aliasing Analysis for Java Bytecode.* ICTAC 2012.
- Spoto, Mesnard, Payet. *A Termination Analyser for Java Bytecode Based on Path-Length.* TOPLAS 2010.
- Doménech, Genaim. *iRankFinder.* http://irankfinder.loopkiller.com
- Brockschmidt, Emmes, Falke, Fuhs, Giesl. *Analyzing Runtime and Size Complexity of Integer Programs (KoAT).* TOPLAS 2016.
- Brockschmidt, Cook, Fuhs. *Better Termination Proving through Cooperation.* CAV 2013. *(the LTS cooperation-program method CeTA checks)*
- Thiemann, Sternagel, et al. *IsaFoR/CeTA — a verified certifier for termination and complexity.* http://cl-informatik.uibk.ac.at/isafor/
- Bagnara, Hill, Ricci, Zaffanella. *Precise Widening Operators for Convex Polyhedra.* SCP 2005.

## Contributors

- BAYE Serge Olivier ([John ROBOTANE](https://github.com/robotane)), Université de La Réunion
