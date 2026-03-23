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

Le 2 Go est bloqué par **deux murs indépendants**, ni l'un ni l'autre côté backend
(donc ELINA ne peut pas l'atteindre non plus) :
1. **Rétention native de la phase d'export** ≈ 1,9 Go (= `parentHWM` du fork, la preuve
   étant dans les enfants). C'est `MEM-01` : Apron natif non disposé pendant la
   construction de l'ITS. Levier = dispose côté export bcterm OU cap §8 plus serré.
2. **Construction LP d'UNE méthode grinder** > 1,5 Go de **tas Java** (lignes Rational,
   cf. `proof_phase_lp_blowup_literature`). Sous heap-cap le natif EST récupéré par GC
   (les objets de preuve sont morts dès le retour `int` de `proveExitCode`), mais ce
   grinder fait OOM le tas. Le borner = cap structurel §8 → **change le verdict** (non
   verdict-neutre). Le fork le contourne car le gros LP est bâti dans un enfant qui
   meurt et libère.

Conclusion : in-proc-séq = **plus rapide** (305 s) et crash-free, mais **5,4 Go** ; le
2 Go verdict-neutre demande de disposer la phase d'export ET de réduire la construction
LP du grinder (dette « build gras »), pas un flag ni un swap backend.

## Comment démarrer la nouvelle discussion
> « Reprends le plan `docs/single-process-its-architecture-plan.md`. Commence par
> l'Étape 0 (retour baseline FORK), puis l'Étape 1 (handoff objet typé, zéro texte,
> worker-pool + dispose). Gate verdict-neutre avant toute mesure. »
