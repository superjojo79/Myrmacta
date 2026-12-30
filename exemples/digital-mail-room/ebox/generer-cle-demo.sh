#!/usr/bin/env bash
# Clé de démonstration du faux serveur eBox (#141, registre §193). Génère localement, dans cle-demo/
# (jamais committé, voir .gitignore) : une clé privée RSA en PEM PKCS#8 et un certificat auto-signé
# dont l'empreinte SHA-256 alimente oauthCertThumbprint. Le faux serveur ne vérifie pas la signature :
# cette clé n'existe que parce que le connecteur exige OAuth v5 en PRIVATE_KEY_JWT. Aucun secret réel.
#
#   cd exemples/digital-mail-room/ebox && ./generer-cle-demo.sh
set -euo pipefail
cd "$(dirname "$0")"

if ! command -v openssl >/dev/null 2>&1; then
  echo "openssl est requis (Git Bash l'embarque)" >&2
  exit 1
fi

mkdir -p cle-demo
# Empêche Git Bash (MSYS) de réécrire « /CN=… » en chemin Windows (« C:/Program Files/Git/CN=… »).
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out cle-demo/cle-privee-demo.pem 2>/dev/null
openssl req -new -x509 -key cle-demo/cle-privee-demo.pem -out cle-demo/certificat-demo.pem -days 3650 \
  -subj "/CN=myrmacta-ebox-demo/O=Myrmacta demo/C=BE" 2>/dev/null
thumbprint="$(openssl x509 -in cle-demo/certificat-demo.pem -noout -fingerprint -sha256 | cut -d= -f2 | tr -d ':')"

echo "Clé de démonstration générée dans cle-demo/ (non committée)."
echo
echo "À reporter dans le connecteur (config/connecteur-ebox-demo.exemple.json) :"
echo
echo "  oauthClientId      : commune-demo (ou un autre nom, libre)"
echo "  oauthCertThumbprint: $thumbprint"
echo "  oauthPrivateKey    : le contenu de cle-demo/cle-privee-demo.pem ci-dessous"
echo
cat cle-demo/cle-privee-demo.pem
