#!/usr/bin/env bash
# Crée par l'API le connecteur eBox de la démo digital-mail-room (#141, registre §193), à lancer après
# ebox/generer-cle-demo.sh et avec l'application et le faux serveur eBox démarrés. L'interface
# « Admin → Connecteurs » sait aussi saisir les champs structurés (mapping, defaultFields) de ce connecteur ;
# ce script automatise sa création par l'API existante, avec la session de l'administrateur de démonstration
# (login Keycloak comme un navigateur, puis le jeton CSRF) — aucun contrôle n'est contourné.
#
#   cd exemples/digital-mail-room/ebox && ./creer-connecteur-ebox-demo.sh
#
# Surchargeable : DEMO_APP_URL, DEMO_USER, DEMO_PASSWORD, DEMO_OAUTH_CLIENT_ID.
# N'affiche jamais la clé privée ; n'imprime que l'identifiant du connecteur créé.
set -euo pipefail
cd "$(dirname "$0")"

app_url="${DEMO_APP_URL:-http://localhost:8080}"
user="${DEMO_USER:-demo}"
password="${DEMO_PASSWORD:-demo}"
oauth_client_id="${DEMO_OAUTH_CLIENT_ID:-commune-demo}"
exemple="../config/connecteur-ebox-demo.exemple.json"
cle="cle-demo/cle-privee-demo.pem"
cert="cle-demo/certificat-demo.pem"

for f in "$exemple" "$cle" "$cert"; do
  [[ -f "$f" ]] || { echo "manquant : $f (lancer d'abord ./generer-cle-demo.sh)" >&2; exit 1; }
done
command -v curl >/dev/null 2>&1 || { echo "curl est requis" >&2; exit 1; }
command -v openssl >/dev/null 2>&1 || { echo "openssl est requis (Git Bash l'embarque)" >&2; exit 1; }
# Pas de MSYS_NO_PATHCONV/MSYS2_ARG_CONV_EXCL ici : aucune commande ne prend d'argument chemin Unix,
# et MSYS2_ARG_CONV_EXCL='*' fait échouer curl (exit 23) sur ce Git Bash.

jar="$(mktemp)"; payload="$(mktemp)"; form="$(mktemp)"
trap 'rm -f "$jar" "$payload" "$form"' EXIT

# --- session de l'administrateur de démonstration (comme un navigateur) -----------------------------------------
# 1) Une page non-API non authentifiée renvoie vers Keycloak, dont le realm sert le formulaire de connexion
#    (les requêtes /api/* reçoivent un 401 sans redirection).
redirect="$(curl -sS -c "$jar" -o "$form" -w '%{redirect_url}' "$app_url/")"
[[ -n "$redirect" ]] || { echo "pas de redirection d'authentification : l'application répond-elle sur $app_url ?" >&2; exit 1; }
curl -sS -b "$jar" -c "$jar" -L -o "$form" "$redirect"
action="$(sed -n 's/.*<form[^>]* action="\([^"]*\)".*/\1/p' < "$form" | head -n1 | sed 's/&amp;/\&/g')"
[[ -n "$action" ]] || { echo "formulaire de connexion Keycloak introuvable" >&2; exit 1; }

# 2) Connexion, puis retour dans l'application : la session et le cookie XSRF sont posés.
status="$(curl -sS -b "$jar" -c "$jar" -L -o "$form" -w '%{http_code}' \
  --data-urlencode "username=$user" --data-urlencode "password=$password" --data-urlencode "credentialId=" \
  "$action")"
[[ "$status" == 200 ]] || { echo "échec de connexion (HTTP $status) : vérifier DEMO_USER/DEMO_PASSWORD" >&2; exit 1; }
xsrf="$(awk '$6 == "XSRF-TOKEN" { print $7 }' "$jar" | tail -n1)"
[[ -n "$xsrf" ]] || { echo "cookie XSRF-TOKEN introuvable : la session ne s'est pas établie" >&2; exit 1; }

# --- charge utile : l'exemple, les trois champs <…> remplis par la clé générée ---------------------------------
thumbprint="$(openssl x509 -in "$cert" -noout -fingerprint -sha256 | cut -d= -f2 | tr -d ':')"
export CLIENT_ID="$oauth_client_id" THUMBPRINT="$thumbprint" KEY="$cle"
awk '
  /^  "_commentaire"/ { next }
  /oauthClientId/      { gsub(/<client OAuth v5[^"]*>/, ENVIRON["CLIENT_ID"]) }
  /oauthCertThumbprint/{ gsub(/<empreinte SHA-256[^"]*>/, ENVIRON["THUMBPRINT"]) }
  /oauthPrivateKey/    { printf "    \"oauthPrivateKey\": \""; while ((getline line < ENVIRON["KEY"]) > 0) printf "%s\\n", line; print "\","; next }
  { print }
' "$exemple" > "$payload"

# --- création du connecteur (TENANT_ADMIN + CSRF, comme l'interface d'administration) ---------------------------
response="$(curl -sS -b "$jar" -c "$jar" -o "$form" -w '%{http_code}' \
  -X POST "$app_url/api/connectors" -H "Content-Type: application/json" -H "X-XSRF-TOKEN: $xsrf" \
  --data-binary "@$payload")"
if [[ "$response" != 201 ]]; then
  echo "échec de la création (HTTP $response) :" >&2
  sed 's/.*"message" *: *"\([^"]*\)".*/\1/' < "$form" | head -n5 >&2
  exit 1
fi
id="$(sed 's/.*"id" *: *"\([^"]*\)".*/\1/' < "$form" | head -n1)"
echo "Connecteur eBox de la démo créé (id $id, client OAuth « $oauth_client_id »)."
echo "Prochain passage du connecteur dans 60 s environ ; un reset de la base efface aussi ce connecteur."
