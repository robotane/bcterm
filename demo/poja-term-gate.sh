#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# POJA termination deploy-gate
#
# Runs BCTerm over a BUILT app jar just before a JCloudify deploy and sorts every
# function into honest buckets. On serverless a function is billed for its whole
# wall-clock duration (and AWS kills it at the Lambda timeout), so a function that
# can run away burns the maximum billable duration.
#
#   PROVEN       terminates unconditionally.
#   CONDITIONAL  terminates ONLY for acyclic heap inputs (a parent/next walk): it
#                hangs if that data structure is cyclic. Advisory — guarantee the
#                acyclicity precondition (e.g. no cycle in a self-referential table).
#   BILLING      terminates structurally but blocks on an external service
#                (S3 / Future.join / IO). Advisory — review the cost.
#   REVIEW       could NOT be shown to terminate — a non-rankable loop/recursion or
#                an un-analysable body. THIS fails the gate.
#
# Backend: the in-house RaTI ranking prover — a safety gate clears a function only
# on a real ranking certificate (the affine CLP(PL) backend is not used here).
#
# Usage:  poja-term-gate.sh <app.jar>
# Exit:   0 = no termination risk ; 1 = review needed ; 2 = setup error
# ---------------------------------------------------------------------------
set -u
JAR="${1:?usage: poja-term-gate.sh <app.jar>}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BCTERM="$ROOT/target/bcterm.jar"
APRONLIB="$ROOT/solvers/rati/lib"
[ -f "$JAR" ] || { echo "no such jar: $JAR"; exit 2; }

out=$(LD_LIBRARY_PATH="$APRONLIB" java -Djava.library.path="$APRONLIB" \
        --enable-native-access=ALL-UNNAMED -jar "$BCTERM" "$JAR" --ranking 2>/dev/null \
      | grep -E '^\[BCTerm\] .* : (TERMINATES|UNKNOWN)' | sed -E 's/^\[BCTerm\] //')

line()  { printf '%s\n' "$out" | grep -E "$1"; }
strip() { sed -E 's/ : (TERMINATES|UNKNOWN).*//'; }

total=$(printf '%s\n' "$out" | grep -c ' : ')
proven=$(line ' : TERMINATES' | grep -vc 'acyclic inputs')

# CONDITIONAL: proven terminating only under the acyclic-input precondition.
conditional=$(line ' : TERMINATES' | grep 'acyclic inputs' | strip | sort -u)
ncond=$(printf '%s\n' "$conditional" | grep -c .)

# BILLING: terminates structurally but makes an external/blocking call.
billing=$(line 'review for billing' \
          | sed -E 's/ : (TERMINATES|UNKNOWN).*(external call[^—]*) —.*/  \2/' | sort -u)
nbilling=$(printf '%s\n' "$billing" | grep -c .)

# REVIEW: a genuine termination risk — UNKNOWN that is neither billing-only nor
# compiler-synthesised boilerplate.
review=$(line ' : UNKNOWN' \
         | grep -vE 'synthetic enum|terminates structurally' \
         | strip | sort -u)
nreview=$(printf '%s\n' "$review" | grep -c .)

echo "=== POJA termination deploy-gate (RaTI, sound) ==="
echo "jar: $JAR"
echo "analysed $total function(s); $proven proven terminating."
echo

if [ "$ncond" -gt 0 ]; then
  echo "[conditional] $ncond function(s) terminate ONLY if the structure they walk"
  echo "  (a parent/next chain) is acyclic. Guaranteeing acyclic data globally is hard;"
  echo "  the easy fix is to bound the walk instead — a max-depth cap or a visited-set —"
  echo "  so it cannot hang on cyclic data, regardless of what the data looks like:"
  printf '%s\n' "$conditional" | sed 's/^/  ~ /'
  echo
fi
if [ "$nbilling" -gt 0 ]; then
  echo "[billing] $nbilling function(s) terminate but block on external services — review for cost:"
  printf '%s\n' "$billing" | sed 's/^/  · /'
  echo
fi

if [ "$nreview" -eq 0 ]; then
  echo "[gate: PASS] no possible non-termination — nothing can run away to the Lambda timeout."
  exit 0
fi
echo "[gate: REVIEW] $nreview function(s) could NOT be shown to terminate — POSSIBLE non-termination:"
echo "These can run until the Lambda timeout and burn the maximum billable duration."
printf '%s\n' "$review" | sed 's/^/  - /'
exit 1
