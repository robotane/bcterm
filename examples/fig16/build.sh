#!/usr/bin/env bash
# Compiles the Figure-16 reconstructions to Java-8 bytecode (the level the
# BCTerm importer / its ASM reader supports) and packages one jar per program,
# inner classes included. Run from anywhere.
set -eu
cd "$(dirname "$0")"
rm -rf classes jars
mkdir -p classes jars
javac --release 8 -d classes *.java
for f in *.java; do
  name="${f%.java}"
  members=()
  for c in classes/"$name".class classes/"$name"\$*.class; do
    [ -e "$c" ] && members+=("${c#classes/}")
  done
  ( cd classes && jar cf "../jars/$name.jar" "${members[@]}" )
done
echo "Built $(ls jars/*.jar | wc -l) jars in examples/fig16/jars/"
