# BCTerm

A Java bytecode termination analyser based on the path-length abstract domain.
BCTerm generates a CLP(PL) program from a Java `.class` file — if that CLP program
terminates, the original bytecode terminates (Spoto, Mesnard, Payet — TOPLAS 2010).

## Features

- CFG construction from Java bytecode (via ASM)
- Preliminary abstract analyses: aliasing, pair-sharing, cyclicity, path-length
- CLP(PL) export in BinTerm/NTI+cTI input format
- Optional termination proof via BinTerm or SWI-Prolog/CLP(Q) validation

## Getting Started

### Prerequisites

- Java 8 or higher
- Maven 3.x

### Build

```bash
mvn clean package          # compiles, tests, and produces target/bcterm.jar
```

### Usage

```bash
# Analyse a built-in example (sharing / linkedlist / aliasingcall / aliasingsharingcall)
java -jar target/bcterm.jar sharing

# Analyse any .class file
java -jar target/bcterm.jar --class path/to/MyClass.class

# Analyse + validate CLP(Q) syntax with SWI-Prolog
java -jar target/bcterm.jar sharing --solver swipl

# Analyse + prove termination with BinTerm (see solver setup below)
java -jar target/bcterm.jar --class MyClass.class --solver binterm

# Help
java -jar target/bcterm.jar --help
```

The output is a `.pl` file written to `generated/<ClassName>/`.

## Termination Provers

BCTerm generates CLP(PL) programs in the format expected by **BinTerm**
(Mesnard & Payet, Université de La Réunion).  The successor tool **NTI+cTI**
(winning the Termination Competition 2022–2023) handles pure Prolog programs;
for CLP(PL) programs with integer arithmetic, BinTerm remains the reference prover.

| Solver   | What it does                                      | Status        |
|----------|---------------------------------------------------|---------------|
| `binterm`| Proves termination via affine ranking functions   | Needs setup   |
| `swipl`  | Validates CLP(Q) syntax (not a termination proof) | Works out of the box if `swipl` is on PATH |

### BinTerm Setup

BinTerm is a Prolog termination prover for CLP(PL) programs with integer
constraints. Obtain it from the authors (Université de La Réunion), then:

```bash
# Option A — standalone Prolog script
export BINTERM_PL=/path/to/binterm.pl   # runs via swipl

# Option B — compiled executable
export BINTERM_EXE=/path/to/binterm
```

The `cti` tool (pure-Prolog structural termination) is bundled under `solvers/cti/`
as a reference; it does not process CLP(Q) constraints and is not used by default.

### SWI-Prolog Setup

```bash
# Debian/Ubuntu
sudo apt-get install swi-prolog

# macOS
brew install swi-prolog
```

## Project Structure

```
src/main/java/fr/univreunion/bcterm/
  jvm/loader/        ClassFileImporter  — bytecode → BCTerm Program (ASM-based)
  jvm/instruction/   bytecode instruction model
  program/           Program, Method, CFG, BasicBlock
  analysis/          aliasing/, sharing/, cyclicity/, pathlength/, fixpoint/
  clp/               CLP(PL) export pipeline (ClpPlExportCommand, ClpPlExporter, ...)
  solver/            termination prover integration (BinTermProver, SwiPlProver, ...)
solvers/cti/         cTI — constraint-based Termination Inference for pure Prolog
                     (FredMesnard/cTI, Termination Competition winner 2022–2023)
```

## References

- Spoto, Mesnard, Payet — *A Termination Analyser for Java Bytecode Based on Path-Length* (TOPLAS 2010)
- Mesnard, Payet — *NTI+cTI: a Logic Programming Termination Analyzer* (WST 2023)
- NTI (non-termination): https://github.com/etiennepayet/nti
- cTI (termination, pure Prolog): https://github.com/FredMesnard/cTI

## Contributors

- BAYE Serge Olivier ([John ROBOTANE](https://github.com/robotane)), Université de La Réunion
