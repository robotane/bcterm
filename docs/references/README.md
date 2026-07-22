# Reference papers

Each abstract analysis in BCTerm is implemented one-to-one with a published
paper. The PDFs are **not** redistributed here — they are under publisher
copyright (ACM, Springer, IEEE). The citations below resolve on the
publishers' digital libraries, and most authors host a preprint on their own
page.

| Stage       | Paper                                                                                                | Publisher | Package               |
|-------------|------------------------------------------------------------------------------------------------------|-----------|-----------------------|
| Sharing     | Secci & Spoto, *Pair-Sharing Analysis of Object-Oriented Programs*, SAS 2005, LNCS                     | Springer  | `analysis/sharing/`   |
| Cyclicity   | Rossignoli & Spoto, *Detecting Non-cyclicity by Abstract Compilation into Boolean Functions*, VMCAI 2006, LNCS | Springer | `analysis/cyclicity/` |
| Aliasing    | Nikolić & Spoto, *Definite Expression Aliasing Analysis for Java Bytecode*, ICTAC 2012, LNCS           | Springer  | `analysis/aliasing/`  |
| Path-length | Spoto, Mesnard & Payet, *A Termination Analyser for Java Bytecode Based on Path-Length*, ACM TOPLAS 32(3), 2010 | ACM | `analysis/pathlength/` |
| CLP compile | TOPLAS 2010 §7 (Def. 53 — six clause families, incl. divergent calls)                                  | ACM       | `clp/`                |

Ranking and certification background:

| Topic                  | Paper                                                                                          | Publisher |
|------------------------|------------------------------------------------------------------------------------------------|-----------|
| Multi-dimensional ranking | Alias, Darte, Feautrier & Gonnord, *Multi-dimensional Rankings, Program Termination, and Complexity Bounds of Flowchart Programs*, SAS 2010 | Springer |
| Multiphase ranking     | Ben-Amram & Genaim, *On Multiphase-Linear Ranking Functions*, CAV 2017                           | Springer  |
| Transition invariants  | Podelski & Rybalchenko, *Transition Invariants*, LICS 2004                                      | IEEE      |
| Widening operators     | Bagnara, Hill, Ricci & Zaffanella, *Precise Widening Operators for Convex Polyhedra*, SCP 2005   | Elsevier  |
| Complexity bounds      | Brockschmidt, Emmes, Falke, Fuhs & Giesl, *Analyzing Runtime and Size Complexity of Integer Programs* (KoAT), ACM TOPLAS 2016 | ACM |
| Certification          | Thiemann, Sternagel et al., *IsaFoR/CeTA* — <http://cl-informatik.uibk.ac.at/isafor/>            | —         |
| iRankFinder            | Doménech & Genaim — <http://irankfinder.loopkiller.com>                                          | —         |
