#!/usr/bin/env bash
# Mesure PIT, puis arrêt des PostgreSQL embarqués orphelins qu'elle a laissés (TODO §161).
# Les arguments vont à Maven : scripts/mutation.sh -Dpit.threads=10
set -u
cd "$(dirname "${BASH_SOURCE[0]}")/.."

java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}java"
classpath_file=target/mutation-reaper-classpath.txt
arguments_file=target/mutation-reaper-java.args
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) separator=';' ;;
  *) separator=':' ;;
esac

# Sur EXIT : le nettoyage a lieu aussi quand PIT échoue (seuil) ou est interrompu.
reap() {
  status=$?
  if [[ -f "$classpath_file" ]]; then
    # Fichier d'arguments : le classpath dépasse la longueur de ligne de commande de Windows.
    {
      printf -- '-cp\n"target/test-classes%s' "$separator"
      tr '\\' '/' < "$classpath_file" | tr -d '\r\n'
      printf '"\n'
    } > "$arguments_file"
    "$java_bin" "@$arguments_file" be.myrmacta.support.EmbeddedPostgresReaper || status=1
  else
    echo "Nettoyage des PostgreSQL orphelins non lancé : le build s'est arrêté avant le classpath." >&2
  fi
  exit "$status"
}
trap reap EXIT

rm -f "$classpath_file"
# Le classpath de test est écrit avant PIT : le nettoyage ne relance pas Maven.
./mvnw -B -Pmutation test-compile dependency:build-classpath -Dmdep.outputFile="$classpath_file" pitest:mutationCoverage "$@"
