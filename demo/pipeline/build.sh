#!/usr/bin/env bash
# Compile the pipeline demo and package it into a runnable jar.
# Usage (from the repo root or anywhere):  bash demo/pipeline/build.sh
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
src="$here/src"
out="$here/out"
jar="$here/pipeline.jar"

rm -rf "$out"
mkdir -p "$out"

# target Java 11 bytecode (major 55) — the BCTerm class loader reads up to this version
javac -g --release 11 -d "$out" "$src"/pipeline/*.java

jar cfe "$jar" pipeline.Pipeline -C "$out" .

echo "built $jar"
