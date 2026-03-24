# Plan — architecture mono-process « à la Julia »

> But : rendre l'analyse transparente (temps + mémoire, ne prime pas sur l'IDE) en
> supprimant l'overhead par-méthode, pas en accélérant le backend polyèdre. ELINA a
> prouvé empiriquement que le backend n'est PAS le goulot (816s vs 796s, verdicts
> identiques 693/83). Le gap avec Julia 2010 (~4 min mono-process) est **architectural**.

## État de départ (vérifié dans le code, 2026-06-26)

Trois deltas vs Julia, **une seule racine** : le seul contrat d'entrée de rati est le
**texte KoAT**.

1. **Fork par méthode** — `RatiProver` forke une JVM par méthode (~774 sur Kitten) :
   cold JIT + init natif Apron à chaque appel. `RatiEngine` (in-process) existe mais
   reste plus lent car il garde le texte ET perd le parallélisme du fork.
2. **Aller-retour texte KoAT** — `bcterm.its.IntegerTransitionSystem` (typé) →
   `KoatPrinter` (sérialise) → `KoatParser.parse` (rati reconstruit SA propre ITS).
   Confirmé : `RatiEngine.proveExitCode(File)` lit en `String text` puis appelle
   `RankMain.proveExitCode(String text)` → `KoatParser.parse(text)`. Fork ET in-process
   paient cette double traduction.
3. **Double passe Apron** — rati a `ranking/ItsInvariants.java` (fixpoint Apron +
   widening) qui **recalcule** les invariants, indépendamment de la passe path-length
   de bcterm (`PLPolyhedron`). C'est le coût #1 mesuré (~53% de la phase de preuve).

Baselines à battre (Kitten FORK, machine de dev) : **796 s / 8,9 Go / 693 TE / 83 UNK**.
Corpus de non-régression : 25 jars `benchmarks/tpdb_julia09/*.jar` (verdicts byte-id) +
suite bcterm `mvn test` (~214/0) + rati (63/63) + CeTA (83 CERTIFIED / 0 REJECTED).

## Architecture cible

Remplacer le **contrat texte** par un **contrat objet typé partagé**, mono-process,
multi-thread, une seule passe Apron.

1. **`its-core` partagé** : extraire le modèle ITS typé (locations, transitions,
   contraintes linéaires, vars) en un module publié indépendamment. Aujourd'hui il en
   existe deux (`bcterm.its.*` et l'ITS interne de rati construite par `KoatParser`) ;
   les unifier. Tue le delta 2 par construction. KoAT/CeTA restent comme format
   **externe** uniquement (CLI standalone + certification).
2. **Handoff objet** : `RankEngine.prove(Its, Invariants, entry)` au lieu de
   `proveExitCode(String)`.
3. **Invariants une fois** : attacher les invariants path-length de bcterm à l'ITS
   typée, les passer en seed à rati ; `ItsInvariants` ne recalcule que le résidu.
   Garder la passe rati en fallback/raffinement (sûreté).
4. **Mono-process parallèle + dispose** : managers Apron `ThreadLocal` (déjà fait),
   `RatiWorkerPool.java` (déjà présent, untracked), dispose Apron (stashé sur rati,
   rend le mono-JVM sans OOM). Bornage par budgets déterministes
   (WORK_BUDGET/BUILD_BUDGET/MPHI/invariantOpBudget/cap §8) au lieu de RLIMIT_CPU.

## Étapes (chacune livrable + mesurable seule)

### Étape 0 — repartir propre
- Sortir la branche ELINA, revenir baseline **FORK pré-dispose** (rati main + bcterm).
- Vérifier `ApronManagers.java` (rati) et `PLPolyhedron.java`/`NegativeRecursionGuard.java`
  (bcterm) repassés à `new Polka(...)` (retirer les imports/usages `elina.OptPoly`).
- Retirer les deps `ch.ethz.elina:elina` des deux `pom.xml`.
- Restaurer `lib/` et `solvers/rati/lib/` aux .so stock (backup dans
  `benchmarks/external/_rati_lib_backup/`).
- `mvn -q -DskipTests package` OK des deux côtés + un run de fumée.

### Étape 1 — tuer deltas 1+2 (VERDICT-NEUTRE par construction)
Objet : worker-pool in-process + **handoff objet typé (zéro texte)** + dispose.
- Définir `its-core` (ou, étape minimale, exposer un `RankEngine.prove(Its, entry)` côté
  rati qui accepte l'ITS typée de bcterm sans passer par `KoatParser`).
- Câbler `RatiProver`/`RatiEngine` pour construire l'objet ITS directement et le passer
  à rati ; supprimer `KoatPrinter`→texte→`KoatParser` du chemin interne.
- Activer le worker-pool (`RatiWorkerPool`) + dispose ; garder le fork en fallback.
- **Gate** : verdicts **byte-id** vs fork (corpus 25 jars + CeTA 83/0), puis mesure
  Kitten wall/RSS vs 796 s / 8,9 Go. C'est la première vraie mesure du « mono-process
  parallèle SANS texte ».

### Étape 2 — tuer delta 3 (À RISQUE, mesuré)
Objet : invariants portés une fois.
- Attacher les invariants path-length de bcterm à l'ITS ; les injecter comme seed dans
  `ItsInvariants` ; ne recalculer que le résidu.
- **Gate** : corpus **0 diff verdict** + CeTA 83/0 (toute dérive ⇒ STOP, garder le
  fallback recompute), puis re-mesure Kitten.

## Contraintes de travail
- Une seule JVM lourde à la fois.
- Commits réguliers sur rati quand le travail est correct.
- Ne pas affirmer un fait sans mesure ou source.
- rati doit rester publiable indépendamment (dépendance one-way bcterm→rati).

## Résultats mesurés (2026-06-26, branche `single-process-its`)

**Étape 0** faite (baseline FORK propre). **Étape 1 deltas 1+2 livrés** sur le chemin
de preuve dominant : handoff objet typé zéro-texte (`RatiItsBridge` → `RankMain.proveExitCode(Its,start)`),
verdict-neutre par construction (test de fidélité + `mvn test` 218/0/0).

**Crash : cause EXACTE isolée (2026-06-26, `0df46a3`)** = l'**annulation interruptive**,
PAS la concurrence Apron. Sonde scrabbly (n=3 chacun, verdicts byte-identiques quand pas de
crash) :

| Config (in-process + cascade parallèle) | crash |
|---|---|
| `Future.cancel(true)` (interruptif) | **1 / 3** (SIGABRT, `corrupted size vs prev_size`) |
| `Future.cancel(false)` (non-interruptif) | **0 / 3** |

Preuve logique en bonus : `cancel(false)` laisse les tiers perdants tourner **jusqu'au bout**
⟹ **plus** de concurrence Apron soutenue que la config qui crashe, et pourtant zéro crash.
Donc les appels natifs concurrents NE sont PAS le danger (mon ancien « Apron pas thread-safe »
est réfuté : NewPolka réentrant, `ThreadLocal` Polka). Le danger = `Thread.interrupt` (issu de
`cancel(true)`) qui tombe sur un worker **en plein appel JNI**. Le crash n'était d'ailleurs
atteignable **que par le flag de sonde** : en code livré, `rankParallel` n'est jamais exécuté
en in-process (forcé séquentiel dès que in-process actif, `2bb203b`). Donc le défaut expédié
est déjà sain ; `0df46a3` ne corrige que le commentaire trompeur (aucun changement de comportement,
`cancel(true)` conservé pour le parallèle FORK où les espaces d'adressage séparés le rendent sûr).
scrabbly in-proc-seq = exit 0, 203/203 (189 TE / 14 UNK).

**Parallélisme in-process = abandonné (pas un manque, un non-besoin)** : la cascade // existait
pour masquer la latence du **fork** ; en in-process les preuves sont **chaudes**, il n'y a pas de
latence à masquer ⟹ le // n'apporte **aucun gain mesuré**. Récupérable plus tard via `cancel(false)`
SI un gain temps est un jour mesuré, mais non poursuivi.

**Mesure** : `benchmarks/measure.sh` (non-tracké) — scope cgroup-v2 transitoire,
lit `memory.peak` (pic agrégé noyau de TOUT l'arbre : parent + forks + natif Apron/GMP,
zéro échantillonnage). L'ancien échantillonnage `ps`/`VmHWM` à 1 s sous-comptait le
multi-process fork de ~3 Go (ratait les enfants nés/morts entre deux tics) ; le VmHWM
mono-process, lui, était fiable.

**RAM — objectif 2 Go NON atteint, mur architectural (cgroup, scrabbly, §8 cap=8) :**

| Config | RAM pic (cgroup) | wall | verdicts |
|---|---|---|---|
| fork parallèle (ancien défaut) | **14 716 Mo** | 350 s | 203/0 |
| **in-proc séq (nouveau défaut)** | **5 272 Mo** | 290 s | 203/0 |
| in-proc séq `-Xmx768m` | 1 307 Mo | — | **OOM tas Java** |
| in-proc séq `-Xmx1536m` | 2 122 Mo | — | **OOM tas Java** |

⟹ le nouveau défaut in-process est **2,8× plus léger ET plus rapide** que l'ancien
fork-parallèle. (Anciens chiffres `ps` erronés retirés : fork// 11809→14716, fork-séq
3821 non re-mesuré.)

Le 2 Go est bloqué par **un seul mur** (les « deux murs indépendants » de la version
précédente sont RÉFUTÉS par mesure — voir ci-dessous), côté ni backend (donc ELINA ne
l'atteint pas non plus) ni natif :

**Décomposition mesurée 2026-06-26** (`measure.sh`, isolation export-only via
`--acyclic-stats` qui `return` avant la preuve, `-Dbcterm.forkExport=never`, scrabbly) :

| Sonde | RAM pic | note |
|---|---|---|
| export seul (tas défaut) | **5184 Mo** | = tout le pic du run complet (5272), la preuve n'ajoute que +88 Mo |
| export seul `-Xmx1g` | 1535 Mo | **OOM tas Java** `FarkasRanking$Builder.dense:1019` |
| `current` à la sortie | ~5 Mo | le natif Apron est **déjà disposé** (ApronScope + `unitSummary:426`) |

⟹ le pic d'export est **≈ 4,5 Go de TAS Java** (la LP Farkas d'UN grinder densifiée en
`Rational[next]`) **+ ~0,5 Go natif** (pas 1,9 Go). La rétention native est CLOSE par le
travail dispose committé. La cause : la **clause-(6) « divergent-drop » lance des
sous-preuves RaTI in-process PENDANT l'export** (`Main:230 → refineWithDivergentDrop →
FarkasRanking.prove`), et l'une tombe sur un grinder dont `Builder.dense` gonfle chaque
ligne creuse `Map<Integer,Rational>` en `Rational[next]` (next énorme) ⟹ OOM tas.

Conclusion corrigée : **le « dispose côté export » est un levier MORT** (plafond ~0,5 Go
natif, déjà géré par GC). Le mur RAM réel = la **LP dense Rational d'UN grinder sur le
tas Java**, qui surgit dans l'export (via divergent-drop) ET dans la boucle de preuve —
c'est le MÊME mur que la dette « build gras » (`proof_phase_lp_blowup_literature`).

**Localisation finale (mesurée 2026-06-26, scrabbly) :**
- export sans divergent-drop = **1421 Mo** ; run complet sans divergent-drop = **5225 Mo**
  ⟹ le grinder est dans la **boucle de preuve principale**, pas seulement le divergent-drop
  ⟹ **forker le seul divergent-drop ne réduit PAS le pic** (la boucle le rejoue in-process).
- `-Dbcterm.timeMethods` : les méthodes les plus lourdes sont prouvées **TERMINATES**
  (Board.moveSelectedPieceTo 18,6 s, BaseActor.loadAnimationFromFiles 16,8 s,
  getValidMovesFromOff 9,4 s) ⟹ **les borner par budget COÛTE des verdicts** (pas verdict-neutre).
- Le fork **ne réduit pas le pic** : la LP de 4,5 Go est celle d'**une seule** méthode dure ;
  in-process le pic = base 0,7 Go + 4,5 ; fork-séq le pic = parent tenant l'ITS 1,4 Go +
  enfant 4,5 ⟹ ≥ in-process (d'où fork// mesuré à 14,7 Go, pire). Le fork évite l'OOM-**tas**
  (chaque enfant son tas, l'OS récupère), pas le **pic** whole-tree.

⟹ **STOP sur la cible 2 Go.** Aucun levier verdict-neutre à faible risque ne l'atteint :
le pic est la LP exacte-rationnelle dense d'une méthode légitimement dure et **prouvée
TERMINATES**. Le seul angle verdict-neutre résiduel est une **LP creuse** (consommer la
`Map<Integer,Rational>` sans densifier — même programme linéaire, mêmes verdicts, RAM ET
temps ↓), mais c'est un **refactor du simplexe rationnel exact correctness-critical**
(byte-identité CeTA dépend de la séquence de pivots ; fill-in de Bareiss peut redensifier)
⟹ **travail différé à entreprendre délibérément, PAS en autonomie**. Plancher livré =
in-proc-séq **290 s / 5,2 Go**, crash-free, 2,8× plus léger ET plus rapide que l'ancien
fork// — c'est la config par défaut expédiée.

### Étape 2 — NO-GO mesuré (2026-06-26)

Avant de coder le seed, on a mesuré son **plafond absolu** : Kitten FORK, invariants
forcés OFF (`-Drati.invariantMaxLocations=1`) vs ON (défaut), A/B back-to-back même machine.

| Config | wall | TERMINATES | UNKNOWN | RAM pic (cgroup) |
|---|---|---|---|---|
| invariants **OFF** | **1493,9 s** | 693 | 84 | 10 899 Mo |
| invariants **ON** | **1629,5 s** | 693 | 84 | 10 724 Mo |

Deux faits, tous deux contre l'étape 2 :
1. **Δverdict = 0 sur Kitten** : les invariants n'achètent **aucune** preuve (693/84
   identiques). Les 2 verdicts qu'ils gagnent (`KnapsackDP.consoleDisplay`, `Nested.main`,
   mesurés par sonde corpus) sont hors-Kitten.
2. **Δwall = +135,6 s pour ON** (un coût, pas un gain) = coût TOTAL de la passe
   recalculée from-scratch sur Kitten ≈ **9 %** du wall (pas les 53 % d'un autre contexte).

Le seed ne peut récupérer qu'une **fraction** de ces 136 s (il supprime le résidu
déjà-couvert, pas le calcul du résidu), il **ajoute** un coût d'export (matérialiser les
états forward `in` de `ReturnSummaries.unitSummary`, jetés aujourd'hui), et il porte le
**risque de fausse prémisse Farkas (lying YES)** : un invariant bcterm faux mappé sur les
formels rati = verdict non-sound. Échanger ce risque contre une fraction de 9 % pour
**zéro verdict** sur la cible ⟹ **STOP, on garde le fallback recompute** (conforme à la
règle « toute dérive ⇒ STOP »). Localisation technique conservée pour mémoire : la
duplication n'est PAS `PLPolyhedron` (relations de transition Def 29) mais le point-fixe
forward par-méthode `ReturnSummaries.unitSummary` (`Map<BasicBlock,PLPolyhedron> in`,
widening aux têtes de boucle) qui calcule puis **jette** les états forward par-bloc — seul
candidat mappable sainement (projeter sur sorties + renommer `lo_k→LI_k`/`so_k→SI_k`).

### Jambe A (mono-process) — GAIN KITTEN MESURÉ (2026-06-26)

Validation directe de la thèse du doc : FORK vs INPROC back-to-back même machine,
même régime de charge (absolus gonflés ~2× par la contention système → ratio seul lisible).

| Config | wall | RAM pic (cgroup) | TERMINATES | UNKNOWN |
|---|---|---|---|---|
| FORK | 1615 s | 10 418 Mo | 693 | 83 |
| **INPROC** | **1155 s** | **5 867 Mo** | 693 | 83 |
| **Δ** | **−28,5 %** | **−44 %** | **=** | **=** |

Le mono-process (deltas 1+2, livrés) **n'est PAS neutre** : −28,5 % temps ET −44 % RAM,
**byte-identique**. Acquis. Mais 1155 s ≫ ~240 s Julia : le résidu est le **travail de
preuve** (le monolithe LP Farkas dense, `FarkasRanking:1007` / `LinearProgram:252`,
~850×1600). ⚠️ Absolus contaminés par la charge — réétalonner **au repos** avant toute
conclusion chiffrée vs Julia (le 796 s doc = ce même ordinateur au repos, pas « machine lente »).

**Prochain levier = décomposition SCC / rank-and-remove** (forme KoAT/Julia : ranker un
sous-ensemble, retirer les transitions strictement orientées, récurser ; chaque LP reste
petite → taille temps ET RAM résiduelle, verdict-neutre, garde-fou byte-id CeTA). Détail
des 4 jambes (A acquise, B=#1 décomposition, C variables-libres-sans-split = risque byte-id,
D dispose-in-rati) dans le handoff de la branche `julia-shape-proof`.

## Comment démarrer la nouvelle discussion
> « Reprends le plan `docs/single-process-its-architecture-plan.md`. Jambe A
> (mono-process) acquise et mesurée. Crée la branche `julia-shape-proof` depuis
> `single-process-its` et attaque la jambe B (décomposition SCC) : commence par
> l'étape 0 lecture-seule (localiser où la LP monolithique se forme dans la cascade
> rati), propose le design AVANT de coder, gate byte-id CeTA avant toute mesure. »
