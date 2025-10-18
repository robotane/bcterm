#!/usr/bin/env bash
# Figure-16-style termination table over the TPDB/Julia09 corpus.
# Columns (exactly measurable): program, M (methods), B (bytecodes), TE (methods
# proved terminating), U (UNKNOWN), time (ms wall). PR/PA/PL/proof split and N/S
# loop classification are deferred (see chat).
set -u
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JARDIR="$ROOT/benchmarks/tpdb_julia09"
JAR="$ROOT/target/bcterm.jar"
export LD_LIBRARY_PATH="$ROOT/lib"

printf '%-22s %4s %5s %4s %4s %9s\n' program M B TE U "time(ms)"
printf '%-22s %4s %5s %4s %4s %9s\n' "----------------------" "---" "-----" "---" "---" "---------"

for jar in "$JARDIR"/*.jar; do
  name=$(basename "$jar" .jar)

  # B: raw JVM bytecodes across all classes in the jar.
  tmp=$(mktemp -d)
  ( cd "$tmp" && unzip -qo "$jar" >/dev/null 2>&1 )
  B=$(find "$tmp" -name '*.class' -exec javap -p -c {} \; 2>/dev/null \
        | grep -cE '^[[:space:]]+[0-9]+:')
  rm -rf "$tmp"

  # Run BCTerm (portfolio), timing the wall clock.
  start=$(date +%s%3N)
  out=$(java -Djava.library.path="$ROOT/lib" -jar "$JAR" "$jar" --portfolio 2>/dev/null)
  end=$(date +%s%3N)
  ms=$((end - start))

  verdicts=$(echo "$out" | grep -E '^\[BCTerm\] .*: (TERMINATES|UNKNOWN|NOT_AVAILABLE)')
  M=$(echo "$verdicts" | grep -c ':')
  TE=$(echo "$verdicts" | grep -c 'TERMINATES')
  U=$(echo "$verdicts" | grep -c 'UNKNOWN')

  printf '%-22s %4s %5s %4s %4s %9s\n' "$name" "$M" "$B" "$TE" "$U" "$ms"
done
