#!/usr/bin/env bash
# Fetch the CeTA executable (Univ. Innsbruck, IsaFoR/CeTA — an Isabelle/HOL-verified
# proof certifier) used to formally check the termination certificates BCTerm/RaTI
# emit for the path-length integer transition system. The binary is large (~20 MB,
# statically linked) and version-pinned, so it is fetched on demand, not committed
# (see .gitignore). The CPF schema (cpf3.xsd, lts.xsd) and a reference certificate
# ARE committed, as the stable contract the exporter targets.
#
# Usage: solvers/ceta/fetch.sh   ->  solvers/ceta/ceta  (executable)
set -eu
HERE="$(cd "$(dirname "$0")" && pwd)"
VERSION="3.8"

case "$(uname -s)-$(uname -m)" in
  Linux-x86_64)   URL="https://isafor-ceta.uibk.ac.at/bin/linux_intel/ceta" ;;
  Linux-aarch64)  URL="https://isafor-ceta.uibk.ac.at/bin/linux_arm/ceta" ;;
  Darwin-x86_64)  URL="https://isafor-ceta.uibk.ac.at/bin/macos_intel/ceta" ;;
  Darwin-arm64)   URL="https://isafor-ceta.uibk.ac.at/bin/macos_arm/ceta" ;;
  *) echo "Unsupported platform $(uname -s)-$(uname -m); see https://isafor-ceta.uibk.ac.at/" >&2; exit 1 ;;
esac

echo "Fetching CeTA $VERSION from $URL ..."
curl -fsSL -o "$HERE/ceta" "$URL"
chmod +x "$HERE/ceta"
got="$("$HERE/ceta" --version 2>&1 | head -1)"
echo "Installed CeTA: $got  ->  $HERE/ceta"
[ "$got" = "$VERSION" ] || echo "WARNING: expected version $VERSION, got '$got' (upstream may have moved)." >&2
