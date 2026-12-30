#!/usr/bin/env bash
# Signature des paquets d'overlay WebAssembly (issue #200, registre §197). L'opérateur signe avec SA propre clé :
# la clé privée reste hors du dépôt, hors du serveur Myrmacta et hors du répertoire des overlays (consigne de
# l'opérateur, que « sign » vérifie à chaque signature).
#
#   scripts/overlay-sign.sh keygen <clé-privée>
#   scripts/overlay-sign.sh public-key <clé-privée>
#   scripts/overlay-sign.sh sign <clé-privée> <dossier-overlay>
#
# Prérequis : un JDK 17 ou plus (Ed25519 natif) dans le PATH ou dans JAVA_HOME. Aucune autre dépendance.
# Sous Windows : Git Bash ou WSL, ou « java scripts/OverlaySign.java … » en direct (voir docs/guides/DEPLOIEMENT.md).
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

java_bin=""
if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" ]]; then
  java_bin="${JAVA_HOME}/bin/java"
elif command -v java >/dev/null 2>&1; then
  java_bin="$(command -v java)"
fi
if [[ -z "$java_bin" ]]; then
  echo "java introuvable : installer un JDK 17 ou plus, ou définir JAVA_HOME" >&2
  exit 2
fi

exec "$java_bin" "$script_dir/OverlaySign.java" "$@"
