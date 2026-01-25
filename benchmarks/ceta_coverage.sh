#!/usr/bin/env bash
# CeTA certification coverage over the TPDB/Julia09 corpus.
# For each method: RaTI proves the path-length ITS and exports a CPF LTS certificate
# (rank.jar --cpf); CeTA then formally re-checks it. Tallies CERTIFIED vs REJECTED
# (an exporter/soundness gap to investigate) vs not-exportable (proof shape RaTI uses
# is not yet encoded) vs not-terminating (RaTI did not prove YES — nothing to certify).
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JARDIR="$ROOT/benchmarks/tpdb_julia09"
export LD_LIBRARY_PATH="$ROOT/lib"
RATI="$ROOT/solvers/rati/target/rati.jar"
CETA="$ROOT/solvers/ceta/ceta"
TMP="$(mktemp -d)"

CERT=0; REJ=0; NOEXP=0; NOTERM=0; total=0
for jar in "$JARDIR"/*.jar; do
  j=$(basename "$jar" .jar)
  java -Djava.library.path="$ROOT/lib" -jar "$ROOT/target/bcterm.jar" "$jar" --koat >/dev/null 2>&1
  for k in "$JARDIR/$j.jar.koat.d"/*.koat; do
    [ -f "$k" ] || continue
    m=$(basename "$k" .koat); total=$((total+1))
    out=$(java -Djava.library.path="$ROOT/lib" -cp "$RATI" fr.univreunion.rati.rank.RankMain "$k" --quiet --cpf "$TMP/c.xml" 2>/dev/null)
    if [ "$out" != TERMINATES ]; then NOTERM=$((NOTERM+1)); continue; fi
    if [ ! -s "$TMP/c.xml" ]; then echo "NOT-EXPORTABLE  $j/$m"; NOEXP=$((NOEXP+1)); continue; fi
    v=$("$CETA" "$TMP/c.xml" 2>/dev/null | grep -Eo "CERTIFIED|REJECTED" | head -1)
    if [ "$v" = CERTIFIED ]; then CERT=$((CERT+1));
    else echo "REJECTED        $j/$m"; REJ=$((REJ+1)); cp "$TMP/c.xml" "$TMP/rej_${j}_${m}.xml"; fi
    rm -f "$TMP/c.xml"
  done
done
echo "=================================================="
echo "methods=$total  CERTIFIED=$CERT  REJECTED=$REJ  not-exportable=$NOEXP  not-terminating=$NOTERM"
echo "(of the $((CERT+REJ+NOEXP)) RaTI-YES methods: $CERT certified, $REJ rejected, $NOEXP not-yet-exportable)"
echo "reject dumps (if any) in $TMP/"
