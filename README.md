# BCTerm

A Java bytecode termination analyser based on the path-length abstract domain.
BCTerm builds a CLP(PL) program from a Java `.class` file — if that program
terminates, the original bytecode terminates (Spoto, Mesnard, Payet, *A
Termination Analyser for Java Bytecode Based on Path-Length*, TOPLAS 2010).

The four abstract analyses (sharing, cyclicity, aliasing, path-length) are
implemented one-to-one with their reference papers, then compiled to a CLP(PL)
program (Def 53) and to an explicit **Integer Transition System (ITS)**. Two
termination backends consume these:

| Backend         | Input        | Role                                                        |
|-----------------|--------------|-------------------------------------------------------------|
| **cTI**         | CLP(PL) `.pl`| Paper-faithful backend (Mesnard-Payet); affine ranking.     |
| **iRankFinder** | KoAT `.koat` | Lifts cTI's ranking limits (lexicographic / multiphase / bounded up-counters / multi-location cycles). |
| **KoAT2**       | KoAT `.koat` | Worst-case **complexity bounds** (`O(n)`, `O(n^2)`, …) — a capability cTI/iRankFinder do not provide. |

The default `--portfolio` mode runs cTI first and falls back to iRankFinder for
the methods cTI leaves UNKNOWN, so it never regresses below cTI. `--complexity`
additionally runs KoAT2 on the same ITS to infer a runtime bound per method.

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
| Docker + image  | iRankFinder backend   | build once (below); optional — cTI still works without it.           |
| KoAT2 binary    | complexity bounds     | `solvers/koat/fetch.sh` downloads the static binary; optional.      |

```bash
# clone with submodules (or initialise them afterwards)
git submodule update --init --recursive
```

## Build

```bash
mvn clean package                      # compiles, runs tests, builds target/bcterm.jar
mvn -DskipTests package                # build the jar without running tests
```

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
bcterm <Example.class> [method] [--cti | --irankfinder | --portfolio] [--koat]
```

- omit `method` to analyse every method;
- `--portfolio` (default) = cTI, then iRankFinder for what cTI leaves UNKNOWN;
- `--cti` = cTI only; `--irankfinder` = iRankFinder only;
- `--koat` = also dump each method's KoAT-format ITS next to the `.class`;
- `--complexity` = also run KoAT2 for a worst-case runtime bound per method.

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
# Integer loops (counters, sub/div/shift/bitwise) — all via cTI
bcterm target/classes/fr/univreunion/bcterm/examples/IntLoop.class

# Exceptions (try/catch, null-pointer pruning), Example 5 / Fig 3 of TOPLAS 2010
bcterm target/classes/fr/univreunion/bcterm/examples/Exc.class

# A single method
bcterm target/classes/fr/univreunion/bcterm/examples/Exc.class main_exc_var
```

### The headline: a case cTI cannot rank, iRankFinder can

`Exc.main_exc` is a constant-bounded *increasing* counter (`i += 2; i < 20`).
cTI's affine ranking cannot handle a literal-bounded increasing counter:

```bash
# cTI only → UNKNOWN
bcterm target/classes/fr/univreunion/bcterm/examples/Exc.class main_exc --cti
#   [BCTerm] main_exc(String[]):void : UNKNOWN  (via cTI)

# portfolio (default) → iRankFinder synthesises rank 19 - i → TERMINATES
bcterm target/classes/fr/univreunion/bcterm/examples/Exc.class main_exc
#   [BCTerm] main_exc(String[]):void : TERMINATES  (via iRankFinder)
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
  its/                     Integer Transition System pivot
                             IntegerTransitionSystem / ItsLocation / ItsTransition
                             ItsLinearConstraint / ItsLinearExpression
                             ItsConstraints (Apron → ITS) / KoatPrinter (ITS → KoAT)
  solver/                  BinTermProver (cTI), IRankFinderProver (Docker),
                           KoatProver (complexity), TerminationReporter
  examples/                paper-aligned example sources

solvers/cti/               cTI submodule (FredMesnard/cTI)
solvers/irankfinder/       iRankFinder submodule (costa-group/iRankFinder)
solvers/irankfinder.Dockerfile   slim CLI-only iRankFinder image
solvers/koat/              KoAT2 static binary (fetch.sh) — complexity bounds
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
- Bagnara, Hill, Ricci, Zaffanella. *Precise Widening Operators for Convex Polyhedra.* SCP 2005.

## Contributors

- BAYE Serge Olivier ([John ROBOTANE](https://github.com/robotane)), Université de La Réunion
