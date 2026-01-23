#!/usr/bin/env bash
# RaTI soundness cross-check sweep over TPDB/Julia09.
# For every method in every jar, run --cross-check: each backend (cTI affine,
# RaTI, iRankFinder) ranks the SAME path-length ITS, and the sound provers are
# asked to DISPROVE (recurrent-set / non-termination) any ITS reported
# terminating. A RaTI/iRF YES disproved on the same ITS = unsoundness suspect.
# Output: per-jar logs + an aggregated DISAGREEMENT report.
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JARDIR="$ROOT/benchmarks/tpdb_julia09"
JAR="$ROOT/target/bcterm.jar"
OUT="$ROOT/benchmarks/xcheck_out"
export LD_LIBRARY_PATH="$ROOT/lib"
PER_JAR_TIMEOUT=600

mkdir -p "$OUT"
SUMMARY="$OUT/SUMMARY.txt"
: > "$SUMMARY"

tAud=0; tAff=0; tDis=0; jars=0
echo "=== RaTI soundness cross-check sweep $(date -Iseconds) ===" | tee -a "$SUMMARY"
for jar in "$JARDIR"/*.jar; do
  name=$(basename "$jar" .jar)
  jars=$((jars+1))
  log="$OUT/$name.log"
  timeout "$PER_JAR_TIMEOUT" java -Djava.library.path="$ROOT/lib" -jar "$JAR" \
      "$jar" --cross-check > "$log" 2>&1
  rc=$?
  # Parse the per-jar tally line: "audited N method(s): affine-only support = A, disagreements = D"
  tally=$(grep -E 'audited [0-9]+ method' "$log" | tail -1)
  aud=$(echo "$tally" | grep -oE 'audited [0-9]+' | grep -oE '[0-9]+')
  aff=$(echo "$tally" | grep -oE 'affine-only support = [0-9]+' | grep -oE '[0-9]+$')
  dis=$(echo "$tally" | grep -oE 'disagreements = [0-9]+' | grep -oE '[0-9]+$')
  aud=${aud:-0}; aff=${aff:-0}; dis=${dis:-0}
  tAud=$((tAud+aud)); tAff=$((tAff+aff)); tDis=$((tDis+dis))
  flag=""
  [ "$rc" = 124 ] && flag=" [TIMEOUT ${PER_JAR_TIMEOUT}s]"
  [ "$dis" != 0 ] && flag="$flag  <<< DISAGREEMENT"
  printf '%-26s audited=%-3s affine-only=%-3s disagreements=%-3s%s\n' \
      "$name" "$aud" "$aff" "$dis" "$flag" | tee -a "$SUMMARY"
done
echo "-------------------------------------------------------------------------" | tee -a "$SUMMARY"
printf 'TOTAL  jars=%s  audited=%s  affine-only=%s  disagreements=%s\n' \
    "$jars" "$tAud" "$tAff" "$tDis" | tee -a "$SUMMARY"
echo "" | tee -a "$SUMMARY"
if [ "$tDis" != 0 ]; then
  echo ">>> DISAGREEMENT lines (RaTI/affine YES disproved on the same ITS):" | tee -a "$SUMMARY"
  grep -rn "DISAGREEMENT" "$OUT"/*.log | grep -v SUMMARY | tee -a "$SUMMARY"
else
  echo ">>> CLEAN: no backend disproved any ITS another backend reported terminating." | tee -a "$SUMMARY"
fi
echo "=== done $(date -Iseconds) ===" | tee -a "$SUMMARY"
