# §193 — Faux serveur eBox pour la démo de la mail room

> **Statut :** clos · point de premier niveau · [registre](README.md)

[x] clos (2026-12-30, issue [#141](https://github.com/superjojo79/Myrmacta/issues/141)). Option A choisie par l'auteur : un conteneur
WireMock dans un compose de l'exemple, rien d'ajouté à l'application livrée. Essai réel de bout en bout mené (voir « Constats de
l'essai réel ») : le courrier `EBOX` arrive par le vrai pipeline.

**Constat.** La démo `demo-mailroom` tourne en un seul processus ; le canal eBox (§150) y est invisible : il faudrait une eBox
Enterprise réelle, un onboarding consommateur irréversible et des environnements inaccessibles pendant le développement.

**Décisions.**

- **D-EBOX-DEMO-WIREMOCK.** Le faux serveur vit dans l'exemple seul (`exemples/digital-mail-room/ebox/`) : compose WireMock
  image épinglée `wiremock/wiremock:3.13.3`, publiée sur `127.0.0.1:18091` uniquement, mappings de
  `ebox/wiremock/mappings` et PDF de démonstration dans `ebox/wiremock/__files`. Aucun fichier sous `src/main` ni
  `src/embedded`, aucune dépendance d'exécution : la démo sans eBox garde son fonctionnement en un seul processus.
- **D-EBOX-DEMO-NET.** Aucune garde n'est contournée : le connecteur exige `https` et un suffixe d'hôte autorisé, sauf hôte
  de boucle locale écrit littéralement, que la plateforme permet en `http` quand `APP_ENVIRONMENT=local` et qu'un profil
  `local` ou `test` est actif (§132) — exactement le démarrage de `scripts/demo-mailroom.sh`. Le connecteur de démo
  (`config/connecteur-ebox-demo.exemple.json`) garde donc `allowedHostSuffixes` par défaut et parle au faux serveur en
  `http://localhost:18091`. TLS : aucun certificat à fournir, le faux serveur n'est joint qu'en clair sur la boucle locale.
- **D-EBOX-DEMO-MAPPINGS.** Les mappings sont dérivés des réponses de `FakeEboxServer` (§150) : jeton OAuth v5 — une
  `client_assertion` est exigée, ce qui oblige la clé de démonstration —, Document Provider Registry (l'URL du registre
  de messages est rendue par gabarit vers celui qui appelle), liste des messages filtrée par `recipientPartition`, corps,
  pièce principale, actions (une ouverte, confirmation 204), classement et API Partition. Les specs eBox restent non
  redistribuables (§155) : rien n'y est copié, aucun secret réel. La clé de démonstration (`ebox/generer-cle-demo.sh`,
  openssl : RSA 2048 PEM PKCS#8 et empreinte SHA-256 d'un certificat auto-signé) est générée localement dans
  `ebox/cle-demo/`, jamais committée.
- **D-EBOX-DEMO-TEST.** `EboxDemoWiremockMappingsTest` (test unitaire, sans Docker ni Podman ni nouvelle dépendance) sert
  les mappings par le `HttpServer` du JDK — un petit lecteur du sous-ensemble WireMock utilisé (méthode, chemin, en-têtes,
  paramètres, corps, `bodyFileName`, gabarit d'URL), strict sur les propriétés inconnues comme WireMock, et qui fait échouer
  le test sur toute requête sans mapping correspondant — et fait tourner le vrai connecteur dessus : client HTTP réel,
  fournisseur de jeton réel, garde réelle, lectures directes des API Partition et registre de messages. Un mapping qui
  dérive du contrat attendu (chemin, paramètre, en-tête, forme de réponse) fait échouer la construction. Écartée : une
  dépendance de test WireMock embarquée, plus lourde que ce lecteur.
- **D-EBOX-DEMO-CONNECTOR.** Le connecteur de démo se crée par un script de l'exemple
  (`ebox/creer-connecteur-ebox-demo.sh`, curl) : l'écran « Admin → Connecteurs » envoie encore `mapping` et
  `defaultFields` comme des chaînes, alors que le connecteur exige des objets JSON. Le script passe par l'API existante
  (`POST /api/connectors`, rôle `TENANT_ADMIN` + CSRF), avec la session de l'administrateur de démonstration (login
  Keycloak comme un navigateur) et en lisant `config/connecteur-ebox-demo.exemple.json`, dont il remplit les trois champs
  `<…>` avec la clé générée localement. Aucun contrôle n'est contourné, la clé privée n'est jamais affichée. Le défaut de
  l'écran reste à traiter hors de cette démo.

**Limites.** Le faux serveur rend toujours le même message (un avis de cotisation (démo), d'un expéditeur fictif, de la
partition `myrmacta` ; le journal empêche la reprise, `reset` le fait revenir — et efface aussi le connecteur, à recréer
par le script), ignore `receivedAfter`, ne mémorise pas une action confirmée et ne
connaît qu'un registre, deux partitions, un message ; il n'essaie pas d'être un eBox. Le message de démonstration est en
français seulement : la langue de la démo change les paquets, pas le faux serveur. Les briques eBox du BPMN (action faite,
classement) ne sont pas dans les processus de l'exemple : leurs points d'accès sont couverts par les mappings et le test
au niveau du client.

**Constats de l'essai réel** (2026-12-30, poste Windows + Podman ; essai mené sur une base réinitialisée par
`demo-mailroom.sh reset`). Essayé en vrai : démarrage de la machine Podman existante, lancement du faux serveur par
`podman run` (image `wiremock/wiremock:3.13.3`, `127.0.0.1:18091`, mappings montés en lecture seule), la démo par
`scripts/demo-mailroom.sh`, la clé par `ebox/generer-cle-demo.sh`, le connecteur par
`ebox/creer-connecteur-ebox-demo.sh`, puis constat par l'API d'un courrier `EBOX` avec objet, expéditeur, texte et pièce
PDF dans la file de tri. Non essayé en vrai : `podman compose` — le poste de l'essai a son win-sshproxy cassé (l'API Docker
de la machine Podman n'est pas relayée), le compose y est inutilisable ; le `compose.yml` reste la voie documentée, et
`podman run` l'alternative qui a servi à l'essai.

**Impacte.** `exemples/digital-mail-room/` (README, `ebox/`, `config/connecteur-ebox-demo.exemple.json`),
[spec 49](../specs/49-digital-mail-room.md) § 10, [GETTING-STARTED](../guides/GETTING-STARTED.md) § « Démo de la Digital
Mail Room », `.gitignore` (clé locale), `.gitattributes` (LF du script).

**Tests de référence** : `EboxDemoWiremockMappingsTest`.
