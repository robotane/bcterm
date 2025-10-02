#!/bin/bash
# Fetch the prebuilt KoAT2 static binary (complexity-bounds backend).
#
# KoAT2 (Aprove group, RWTH Aachen) computes worst-case runtime/size complexity
# bounds for integer transition systems — the capability cTI/iRankFinder lack.
# We use the official statically-linked release binary (no OCaml/dune build).
#
# Usage:  solvers/koat/fetch.sh
# Result: solvers/koat/koat2  (executable; gitignored, ~45 MB)
set -e

VERSION="v2.7.0"
REPO="aprove-developers/KoAT2-Releases"
DIR="$(dirname "$(readlink -f "$0")")"
OUT="$DIR/koat2"

if [ -x "$OUT" ]; then
    echo "KoAT2 already present: $OUT"
    exit 0
fi

command -v zstd >/dev/null || { echo "ERROR: zstd is required (install zstd)."; exit 1; }

echo "Fetching KoAT2 $VERSION static binary..."
TMP="$(mktemp -d)"
if command -v gh >/dev/null; then
    gh release download "$VERSION" --repo "$REPO" --pattern 'koat2_static.zst' --dir "$TMP" --clobber
else
    URL="https://github.com/$REPO/releases/download/$VERSION/koat2_static.zst"
    curl -sSL -o "$TMP/koat2_static.zst" "$URL"
fi

zstd -d -f "$TMP/koat2_static.zst" -o "$OUT"
chmod +x "$OUT"
rm -rf "$TMP"
echo "Installed: $OUT"
"$OUT" analyse --help >/dev/null 2>&1 && echo "Smoke test OK." || echo "WARNING: smoke test failed."
