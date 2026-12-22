# §169 — Plusieurs interfaces applicatives par instance

> **Statut :** ouvert · point de premier niveau · [registre](README.md)

**Décision (2026-12-14, l'auteur).** Une instance peut porter **plusieurs interfaces applicatives** (§167), adressées par un
identifiant : `/app/<id>/…` (service du portail : lot suivant). Elles pourront à terme s'appeler l'une l'autre.

- **Identifiant** : celui que déclare `app.yaml` (ligne `id:` de premier niveau, sans guillemets), en kebab-case de 64 caractères au
  plus (`[a-z][a-z0-9-]{0,63}`). C'est la clé de stockage `(tenant_id, app_id)` et la clé de l'entrée `UI_APP` du bundle.
  Une clé qui n'est pas l'identifiant déclaré est refusée au plan (`BLOCKED`), jamais corrigée en silence.
- **Bundle** (format 4 inchangé) : une entrée `UI_APP` par interface ; dans l'archive ZIP, `ui/<id>/…` (l'arborescence y est
  conservée). Un ancien bundle (clé `app`, fichiers à plat sous `ui/`) reste lisible : il est rangé sous l'identifiant de son
  `app.yaml`, refusé s'il n'en déclare pas de valide.
- **Import** : chaque interface est validée et remplacée en bloc, avec sa propre version. Une interface **absente** d'un bundle
  **reste en place** (le retrait explicite viendra d'une action dédiée).
- **Bornes** : 20 interfaces par instance et par bundle ; 40 Mio cumulés, mesurés en octets du document JSON (le bundle plafonne à
  50 Mio : l'export de l'instance reste possible) ; les bornes par interface de §167 s'appliquent à chacune. Contrôlées au plan,
  en comptant les interfaces que le même bundle a déjà planifiées (celles qu'il remplace ne comptent qu'une fois), puis à
  l'application ; deux imports simultanés pourraient dépasser le plafond d'une interface (administration, un import à la fois).
- **Lecture de `id:`** : ligne de premier niveau de `app.yaml`, guillemets et commentaire de fin de ligne admis ; deux lignes
  `id:` ou une valeur hors forme = refus (échec fermé). La migration 060 applique la même expression.
- **Compatibilité** : le format de bundle reste 4, mais le sens de `key` et de `path` change ; une instance d'avant §169 refuse
  un tel bundle (« key must be 'app' ») au lieu de signaler la version. Échec fermé, sans corruption.
- **Migration** (changeSet 060) : la ligne existante prend l'identifiant de son `app.yaml`, à défaut `app` (ce repli ne peut être ré-importé : l'interface devra être réimportée sous son id).
- **Hors périmètre** : les appels d'une interface à une autre (à cadrer avant tout code : l'identifiant est leur espace de noms
  stable) ; le service HTTP des interfaces (lot suivant).

**Portail applicatif — coquille et CSP (A3a.1, 2026-12-14).** Pas de seconde chaîne de sécurité : dupliquer la configuration OIDC dans une
chaîne dédiée n'apporterait rien que la chaîne BFF (session, CSRF, `ApiAuthenticationEntryPoint`) ne fasse déjà, et ajouterait deux
configurations de connexion à garder identiques. `/app/**` reste dans la chaîne BFF (`@Order(5)`) ; seule sa CSP diffère
(`SecurityHeadersCustomizer` écrit exactement une CSP par réponse : `APP_CONTENT_SECURITY_POLICY` pour `/app` et `/app/**`, l'ancienne
ailleurs). Celle du portail : `default-src 'none'`, `script-src`, `style-src`, `font-src`, `connect-src` à `'self'`, `img-src 'self' data:`,
`form-action 'self'`, `frame-ancestors 'none'`, jamais `unsafe-inline` ni `unsafe-eval` (le thème sera un fichier servi). `GET /app/<id>`,
`/app/<id>/` et `/app/<id>/<route>` rendent la coquille HTML (`no-store`, `<base href>` calculé depuis l'identifiant validé et le
context-path) si l'interface existe, sinon un 404 vide identique (identifiant inconnu ou mal formé) ; un anonyme est renvoyé à la
connexion avant toute distinction. Le portail n'est jamais replié sur le SPA d'administration. Le renderer (`/app-assets/renderer.js`)
et le service des fichiers `ui/` viennent ensuite.

**État intermédiaire assumé (jusqu'à l'accès par groupes, lot suivant) :** tout utilisateur connecté du tenant, sans groupe ni rôle,
distingue une interface existante (coquille, 200) d'un identifiant inconnu (404) ; la coquille est statique et ne porte aucune donnée
métier. Seul un anonyme n'apprend rien (redirection vers la connexion). Refermé par [§170](170-acces-aux-interfaces-applicatives-par-groupes.md) : accès par groupes, 404 identique.

**Fichiers de l'interface (A3a.2).** `GET /app/<id>/_ui/<chemin>` sert un fichier de l'interface en place. Le chemin doit être exactement
celui d'un fichier (mêmes règles de segments que le bundle : jamais interprété, ni `..`, ni normalisation) ; le type vient de
l'extension seule, liste blanche `yaml`/`yml`, `json`, `svg` (tout autre fichier, même présent dans l'interface, est un 404 : les
actifs binaires ne passent pas encore par le bundle, qui ne porte que du texte UTF-8). Un SVG est servi avec sa propre CSP
`sandbox; default-src 'none'; style-src 'none'; frame-ancestors 'none'` (aucun script ni ressource, même ouvert directement) ; tous : `nosniff`,
`Cross-Origin-Resource-Policy: same-origin`, `Cache-Control: private, no-cache` et `ETag` = SHA-256 (empreinte de l'interface + chemin : toute modification revalide tous les fichiers de l'interface) (304 sur
`If-None-Match`). Interface ou fichier inconnu : même 404. Lecture : l'empreinte de l'interface est relue à chaque requête (requête
légère) et les fichiers ne le sont que si elle a changé ; quatre interfaces au plus restent en mémoire (jusqu'à 8 Mio de texte chacune).
Charge : au plus 2 lectures complètes d'interfaces simultanées pour l'instance, et une seule par interface ; un appel qui ne peut
ni obtenir son tour ni la lecture en cours dans les 2 s reçoit un 503 (`Retry-After: 2`, `no-store`) au lieu de bloquer un thread. Le cache
est borné en nombre (4) et en volume (32 Mi caractères de texte), la dernière interface lue restant toujours en place.

**Clôture d'A3a (A3a.3, revue d'ensemble).** Limites connues et acceptées : (1) un `app.yaml` migré portant deux lignes `id:` prend la
première en SQL alors que l'import Java le refuse : l'interface migrée s'exporte mais son ré-import exige de corriger le fichier ; la ligne
de repli `app` occupe une place (sur 20) et une part du volume tant qu'aucune action de retrait n'existe ; (2) un `GET` anonyme sur
`/app/<id>/_ui/…` est mémorisé par le cache de requêtes de la chaîne BFF : après connexion, l'utilisateur est renvoyé vers ce fichier brut
(même origine, aucune redirection ouverte) ; (3) le temps de réponse d'un 404 diffère légèrement entre interface inconnue et fichier
absent ; sans objet tant que la coquille révèle l'existence, à égaliser avec le contrôle de groupes (contrôle avant toute lecture).

**Renderer du portail (2026-12-22).** Le renderer n'est pas dans ce dépôt : comme le validateur, il est fourni à l'exploitation.
`app.ui.renderer.dir` désigne un dossier contenant `renderer.js` et `renderer.css`, servis tels quels sur `/app-assets/renderer.js` et
`/app-assets/renderer.css` (chaîne BFF : session exigée ; type `text/javascript` / `text/css`, `ETag` = SHA-256, `private, no-cache`,
`Cross-Origin-Resource-Policy: same-origin`). Sans dossier : 404 (échec fermé). Avec un dossier, lecture au démarrage : fichier
régulier (lien non suivi), au plus `app.ui.renderer.max-bytes` (4 Mio par défaut, 16 Mio au plus), conforme à
`app.ui.renderer.sha256-js` / `sha256-css` s'ils sont donnés ; sinon l'instance ne démarre pas. Aucune autre adresse de `/app-assets/`
n'est servie. Le contrat entre le renderer et l'API du portail reste à fixer (lot suivant).

**Contrat de lecture complété (2026-12-22).** Pour qu'un renderer afficher ce que le moteur sait, l'API de lecture du portail ajoute, sans rien
retirer : `workflowStatus` sur `GET /app/<id>/api/dossiers/{id}` (statut du parcours en cours, à défaut du dernier ; `null` si aucun parcours
n'a démarré ; absent des listes) ; sur chaque tâche de `GET /app/<id>/api/tasks`, `key` (identifiant de l'élément BPMN), `workflowStatus` et
`dossierFields` (champs déclarés du dossier, sensibles masqués par le cas d'usage comme dans le détail).

**Index des fichiers (2026-12-22).** `GET /app/<id>/_ui` (avec ou sans `/` final) rend `{"files":[…]}` : les chemins des fichiers de l'interface, triés,
limités aux types servis (`yaml`, `yml`, `json`, `svg`). Le renderer en a besoin : il ne peut pas deviner les écrans qu'aucune navigation ne cite.
Même contrôle d'accès et même 404 vide que pour un fichier (`no-store`, `Cross-Origin-Resource-Policy: same-origin`). Remplace le 404 que ce
chemin nu rendait jusque-là.
