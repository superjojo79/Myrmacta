# Déploiement — au-delà du poste de développement

Ce guide prend le relais de [docs/guides/GETTING-STARTED.md](GETTING-STARTED.md) (environnement de dev local,
infrastructure jetable, un seul tenant `tenant_dev`) pour couvrir ce qui change quand on sort de ce
cadre : construire un artefact déployable, exposer une instance derrière un reverse-proxy, faire
tourner plusieurs tenants, et gérer les comptes réels côté Keycloak.

> **Portée.** Le modèle cible (une instance Spring Boot dédiée par tenant, routage par chemin) est
> **décidé** (décisions n° 13–14, [docs/specs/02-multi-tenant.md](../specs/02-multi-tenant.md))
> et désormais **outillé** ([§31](../decisions/031-decoupage-en-lots-d-implementation.md) points 31/41 — lot `provisioning-tenant`) : un
> `Dockerfile` à la racine du dépôt et un script `scripts/provision-tenant.sh` pour le schéma/rôle
> PostgreSQL par tenant. Le démarrage de l'instance et le bloc reverse-proxy restent des étapes
> documentées (commande / gabarit de config), pas automatisées de bout en bout — voir §4.

------

## 1. Construire l'artefact

```bash
./mvnw clean package
```

Le build Maven embarque le frontend automatiquement (`frontend-maven-plugin` exécute `npm ci` +
`npm run build` en phase `generate-resources`, puis `maven-resources-plugin` copie `frontend/dist`
dans `target/classes/static/`) — pas d'étape manuelle séparée comme en dev local (§7-8 de
[docs/guides/GETTING-STARTED.md](GETTING-STARTED.md)). Le résultat est un jar Spring Boot exécutable unique :

```bash
java -jar target/myrmacta-*.jar
```

Ce jar embarque `LICENSE` (PolyForm Noncommercial 1.0.0), `NOTICE` et `LICENSE-ADDENDUM.md`
(addendum de droit belge), aux entrées `META-INF/LICENSE`, `META-INF/NOTICE` et
`META-INF/LICENSE-ADDENDUM.md` (mêmes octets que les fichiers à la racine du dépôt).
`scripts/check-license-notice-in-jar.sh` échoue si l'un des trois manque ou s'il en diffère.
La CI lance ce contrôle après `./mvnw verify`, avec l'auto-test du script.

### Construire l'image conteneur

Le `Dockerfile` à la racine du dépôt construit une image exécutable en 2 stages :

```bash
docker build -t myrmacta:<tag> .
```

Décisions actées pour cette image (lot `provisioning-tenant`, voir
[docs/ai/requirements/2026-09-08-feature-provisioning-tenant.md](https://github.com/superjojo79/FlowForge/blob/e91aa7b0f1d781e02e8418a72da40cf6b027d9ce/docs/ai/requirements/2026-09-08-feature-provisioning-tenant.md)) :

| Décision | Choix |
|---|---|
| Image de base | `eclipse-temurin:25-jre` (stage runtime) — build avec `eclipse-temurin:25-jdk` (stage build) |
| Utilisateur du conteneur | Non-root dédié (`myrmacta`, UID/GID 10001) |
| Heap JVM par défaut | Dynamique (`-XX:MaxRAMPercentage=75.0`), pas de `-Xmx` fixe — s'adapte à la limite mémoire du conteneur |
| Licence | `LICENSE` et `NOTICE` dans l'image, sous `/usr/share/doc/myrmacta/` (mêmes fichiers que la racine du dépôt et que `META-INF/` du jar) |

```bash
docker run -d --name myrmacta-<tenant_id> -p 127.0.0.1:8081:8080 \
  -e APP_TENANT_ID=<tenant_id> \
  -e DB_URL=jdbc:postgresql://<host>:5432/myrmacta \
  -e DB_USERNAME=myrmacta_<tenant_id> -e DB_PASSWORD=<mot-de-passe-du-role> \
  -e SPRING_PROFILES_ACTIVE=<profil-non-local> \
  -e OAUTH2_ISSUER_URI=<realm-keycloak-reel> \
  myrmacta:<tag>
```

Lier le port applicatif **uniquement à loopback** (`127.0.0.1:8081:8080`).
Ne pas publier `:8080` / `:8081` sur toutes les interfaces (`-p 8081:8080`) :
`server.forward-headers-strategy: framework` honore `X-Forwarded-Proto` tel quel,
et un client distant pourrait forcer HSTS 1 an + `includeSubDomains` sur du HTTP
clair (A4-HSTS-001). Le reverse-proxy local est le seul à joindre l’instance.

`JAVA_OPTS` permet d'ajuster les options JVM sans reconstruire l'image (ex. `-e
JAVA_OPTS="-Dhttps.proxyHost=..."`). `APP_TENANT_ID` (relaxed-binding Spring Boot standard vers
`app.tenant.id`) est la seule variable propre au tenant à passer au conteneur — voir §4 pour le
provisioning du schéma/rôle PostgreSQL correspondant.

> Validation de ce `Dockerfile` dans le cycle qui l'a produit : revue statique + `hadolint` (propre),
> pas de `docker build`/`docker run` réel (environnement d'exécution du cycle sans accès registre
> Docker Hub) — à vérifier par un build réel avant un premier déploiement.

------

## 2. Variables d'environnement — ce qui change par rapport au `.env.local.example` de dev

[`.env.example`](../../.env.example) est le gabarit d'un environnement réel : `APP_ENVIRONMENT=production`,
un profil dédié et des secrets **vides**, si bien que l'instance refuse de démarrer tant qu'ils ne
sont pas renseignés. [`.env.local.example`](../../.env.local.example) est calibré pour le dev local
(`SPRING_PROFILES_ACTIVE=local`), qui autorise des secrets de démo.

`APP_ENVIRONMENT` est le **seul interrupteur « mode dev »** (TODO §95) : le profil `local` est refusé
au démarrage si `APP_ENVIRONMENT` n'est pas `local`, et le profil `test` est refusé quand
`APP_ENVIRONMENT=production` (valeur par défaut). Un `.env` de dev recopié sur un serveur ne peut
donc plus relâcher les contrôles en silence. La boucle locale (webhook `http://localhost`, boîte IMAP
sur `localhost`, y compris `PLAIN`) n'est permise que si `APP_ENVIRONMENT=local` **et** que le profil
est `local` ou `test` (TODO §132). Le profil `test` avec `APP_ENVIRONMENT=staging` démarre encore
(la suite de tests l'utilise) mais n'ouvre pas cette boucle.

Hors profils `local`/`test`, le boot **refuse de démarrer** (fail-fast, décision
D-43, [§43](../decisions/043-secrets-par-defaut-et-hmac-m2m-hors.md) point 43) si :

- `DB_PASSWORD` est vide ou dans la denylist (`myrmacta`, `postgres`, `admin`, `password`) ;
- `M2M_JWT_SECRET` (HMAC M2M) est renseigné — ce mécanisme est **interdit** hors dev/test, voir §7.

Checklist des variables à revoir pour un environnement réel :

| Variable | Dev local | Environnement réel |
|---|---|---|
| `APP_ENVIRONMENT` | `local` | `production` (défaut) ou `staging` — refuse le profil `local`, et le profil `test` en production (TODO §95). La boucle locale (webhook, IMAP) n'est ouverte qu'en `local` (TODO §132) |
| `SPRING_PROFILES_ACTIVE` | `local` | un profil dédié (≠ `local`/`test`, ex. `prod`) pour activer les garde-fous D-43 |
| `APP_DOSSIER_ATTACHMENT_SCAN_TYPE` | `noop` | `clamav` (§8). `noop` est refusé au démarrage en `production`, sauf `APP_DOSSIER_ATTACHMENT_SCAN_NOOP_ACKNOWLEDGED=true` (pièces jointes acceptées sans analyse, risque assumé) ; en `staging`, il est signalé au démarrage (TODO §95) |
| `DB_PASSWORD` | `myrmacta` | mot de passe fort, hors denylist |
| `APP_SECURITY_COOKIE_SECURE` | `false` (HTTP) | `true` (défaut) — exige HTTPS de bout en bout ou une terminaison TLS au reverse-proxy ; `server.forward-headers-strategy: framework` est déjà positionné pour honorer les en-têtes `X-Forwarded-*` **posés par le proxy de confiance** |
| `APP_SECURITY_OIDC_GROUPS_CLAIM` | `groups` (défaut) | Claim du jeton qui porte les groupes de l'utilisateur, repris par **Admin → Groupes** (TODO §114). Keycloak : ajouter au client un mapper « Group Membership » vers `groups` ; Entra ID : émettre la claim `groups` (identifiants GUID). L'appartenance retenue est celle de la dernière connexion. |
| `APP_SECURITY_OIDC_TENANT_CLAIM` / `…_TENANT_CLAIM_VALUE` | `tenant_id` / `app.tenant.id` (défauts) | Claim de l'ID token qui prouve l'appartenance, et sa valeur. Sans Keycloak (Entra ID) : `tid` et l'identifiant de l'annuaire ; un rôle reconnu devient obligatoire. Un enregistrement d'application par instance. |
| `APP_SECURITY_OIDC_ROLES_CLAIM` | `realm_access.roles` (défaut) | Claim des rôles. Entra ID : `roles`. |
| `APP_SECURITY_OIDC_ROLES_TENANT_ADMIN`, `…_WORKFLOW_ADMIN`, `…_DOSSIER_MANAGER`, `…_DOSSIER_VIEWER` | le nom du rôle (défaut) | Valeurs du jeton qui donnent chaque rôle, séparées par des virgules. Une valeur vide pour `TENANT_ADMIN` empêche le démarrage. |
| `APP_SECURITY_HEADERS_ENABLED` | `true` (défaut, à laisser) | `true` — l’app émet HSTS `max-age=31536000; includeSubDomains` (pas de `preload`) hors profils `local`/`test`, seulement si la requête est HTTPS **et** que le pair TCP immédiat est dans `APP_SECURITY_HEADERS_TRUSTED_PROXY_CIDRS`. Ne pas poser un HSTS reverse-proxy **plus court** qui le contredirait. **Depuis TODO §64, `false` hors profils `local`/`test` empêche le démarrage** (fail-fast, même doctrine que `DB_PASSWORD`/§2) — ce n'est plus un coupe-circuit d'urgence. |
| `APP_SECURITY_HEADERS_TRUSTED_PROXY_CIDRS` | défaut (loopback + RFC1918) | Défaut = loopback + RFC1918, **valable pour le modèle Docker+Apache mono-host de ce guide** (§1/§3). ⚠️ Ce défaut couvre aussi les plages d'adresses typiques des bridges Docker et des CIDR de pods Kubernetes — s'il faut un jour sortir de ce modèle mono-host (sidecar, cluster où d'autres charges de travail partagent ce même réseau privé), restreindre cette liste à l'IP réelle du reverse-proxy avant la migration, sous peine de reconstituer la confiance trop large que ce point corrige. |
| `OIDC_CLIENT_SECRET` | `dev-secret-change-me` | secret généré par le client Keycloak réel (§5) |
| `OAUTH2_ISSUER_URI` / `M2M_JWT_SECRET` | vides (M2M désactivé) ou HMAC de test | `OAUTH2_ISSUER_URI` pointant le realm Keycloak réel — jamais `M2M_JWT_SECRET` (§7) |
| `APP_TENANT_ID` (relaxed-binding Spring Boot vers `app.tenant.id`, défaut `tenant_dev` dans `application.yml`) | `tenant_dev` | un identifiant par instance, propre à chaque tenant (§4) |
| `APP_OVERLAYS_ENABLED` et suivantes | `false` (désactivé) | `true` exige `APP_OVERLAYS_DIRECTORY` et au moins une clé `APP_OVERLAYS_TRUSTED_KEYS_0_*` — pas à pas au §22 |

------

## 3. Routage par chemin (décision n° 14)

`server.servlet.context-path: /${app.tenant.id}` est **actif par défaut** dans `application.yml`
(ex. `/tenant_a` pour l'instance `app.tenant.id=tenant_a`) — seul le profil `local`
(`application-local.yml`) le neutralise pour que le poste de dev continue de servir l'application à
la racine `/`. Aucune action nécessaire pour l'activer sur une instance déployée : ne pas passer
`SPRING_PROFILES_ACTIVE=local` suffit à l'exposer sous son préfixe de tenant.

Le SPA servi par l'instance reçoit `<base href="/{context-path}/">` (réécrit au service
d'`index.html`) : assets, routeur et appels API se résolvent contre ce préfixe, liens profonds et
rechargements compris. Le reverse-proxy doit donc publier l'instance **sous le même chemin** que son
context-path (`/tenant_a` → `…/tenant_a`, comme ci-dessous) — jamais en retirant ou réécrivant le
préfixe.

Router ensuite chaque instance depuis un reverse-proxy Apache à configuration **statique** (un bloc par
tenant, ajouté au provisioning — voir [docs/specs/02-multi-tenant.md](../specs/02-multi-tenant.md#routage-vers-linstance--chemin-par-tenant-reverse-proxy-statique)
pour le détail et la justification du choix) :

```apache
# httpd.conf — un bloc par tenant, ajouté au provisioning
# Écraser les X-Forwarded-* clients (mod_headers) puis poser proto=https.
# Sans ça, un client peut envoyer X-Forwarded-Proto: https sur HTTP clair.
RequestHeader unset X-Forwarded-Proto early
RequestHeader unset X-Forwarded-For early
RequestHeader unset X-Forwarded-Host early
RequestHeader unset X-Forwarded-Port early
# RFC 7239 : ForwardedHeaderFilter préfère « Forwarded » (for/proto/host) aux X-Forwarded-*.
RequestHeader unset Forwarded early
RequestHeader unset X-Forwarded-Prefix early
RequestHeader set X-Forwarded-Proto "https"
RequestHeader set X-Forwarded-For "%{REMOTE_ADDR}s"
ProxyPass        "/tenant_a" "http://127.0.0.1:8081/tenant_a"
ProxyPassReverse "/tenant_a" "http://127.0.0.1:8081/tenant_a"
```

Le préfixe n'est jamais réécrit par le proxy : la même URL (préfixe inclus) désigne la ressource
côté client et côté serveur. Ce mécanisme couvre uniformément le trafic humain (SPA, redirection
OAuth2), les webhooks entrants et l'API machine-to-machine (§7) — pas de routage distinct par flux.

> **Rapports CSP (TODO §64).** La CSP applicative pointe un endpoint anonyme et rate-limité
> (`POST .../api/security/csp-reports`, `APP_SECURITY_HEADERS_CSP_REPORT_RATE_LIMIT` par pair TCP,
> défaut 60/min) qui journalise les violations tronquées via `SECURITY_AUDIT`. Aucune action
> opérationnelle requise (même routage par chemin que le reste), mais à connaître pour le
> dimensionnement des logs si le shipping de `SECURITY_AUDIT` est agrégé/alerté.

------

## 4. Provisionner un nouveau tenant

1. **Choisir un identifiant de tenant** (ex. `tenant_b`), unique parmi les instances déployées —
   doit matcher `^[a-z][a-z0-9_]{2,52}$` (3 à 53 caractères — le rôle généré préfixe
   `myrmacta_`, le nom de rôle résultant doit rester ≤ 63 octets).
2. **Créer le schéma et le rôle PostgreSQL dédiés** avec `scripts/provision-tenant.sh` — reproduit
   paramétré le gabarit `docker/postgres/init/01-init-tenant-schema.sql` (celui utilisé pour
   `tenant_dev` en dev local) :
   ```bash
   # Revue du SQL avant application (recommandé) :
   TENANT_DB_PASSWORD='<mot-de-passe-fort>' scripts/provision-tenant.sh tenant_b

   # Application directe contre PostgreSQL (superuser de provisioning) :
   TENANT_DB_PASSWORD='<mot-de-passe-fort>' \
     PGHOST=<host> PGPORT=5432 PGDATABASE=myrmacta PGUSER=<superuser> PGPASSWORD=<mdp-superuser> \
     scripts/provision-tenant.sh tenant_b --apply
   ```
   Échoue explicitement si le schéma `tenant_b` existe déjà (pas d'écrasement). C'est l'option
   retenue par la décision D-41 (**un rôle PostgreSQL par tenant**, [§41](../decisions/041-isolation-postgresql-par-schema-sans-grant-par.md) point 41) —
   un seul rôle superutilisateur partagé entre tenants romprait l'isolation par schéma.
   Voir `scripts/provision-tenant.sh --help` pour le détail des options.
   Ajouter `--instance-dir <dossier> --port <port>` génère en plus, dans `<dossier>`, toute la
   configuration de l'instance (TODO §95) :

   ```bash
   TENANT_DB_PASSWORD='<mot-de-passe-fort>' TENANT_DB_URL=jdbc:postgresql://<host>:5432/myrmacta \
     OIDC_ISSUER_URI=https://keycloak.example/realms/myrmacta OIDC_CLIENT_ID=<client-bff> \
     MYRMACTA_IMAGE=registry.example/myrmacta:<version> \
     PGHOST=<host> PGPORT=5432 PGDATABASE=myrmacta PGUSER=<superuser> PGPASSWORD=<mdp-superuser> \
     scripts/provision-tenant.sh tenant_b --apply --instance-dir /etc/myrmacta/tenants --port 8082
   ```

   L'ancien nom de `MYRMACTA_IMAGE` est encore lu s'il est le seul défini ([docs/RENAMING.md](../RENAMING.md)).
   Un tenant déjà provisionné garde son rôle et son realm : ne pas relancer le script pour les renommer.

   | Fichier | Rôle |
   |---|---|
   | `tenant_b.env` | Variables de l'instance (droits 600, contient `DB_PASSWORD`). Les secrets restés vides (`APP_CONNECTOR_MASTER_KEY`, `OIDC_CLIENT_SECRET`, ClamAV, S3) **empêchent le démarrage** tant qu'ils ne sont pas renseignés. |
   | `tenant_b.compose.env` | Paramètres de [`docker/tenant/compose.tenant.yml`](../../docker/tenant/compose.tenant.yml) (image, port, fichier d'environnement). |
   | `tenant_b.apache.conf`, `proxy-headers.conf` | Bloc reverse-proxy du tenant et en-têtes communs (§3). |
   | `tenant_b.keycloak.sh` | Client `client_credentials` du tenant (§7), par `kcadm.sh`, idempotent. |
   | `tenant_b.realm.json` | Avec `--realm-per-tenant` seulement : realm Keycloak du tenant, sans secret (§19). |

   Le script refuse d'écraser les fichiers d'un tenant déjà généré. Avec `--entra <id_annuaire>`
   ([ENTRA-ID.md](ENTRA-ID.md)), le `.env` vise Entra ID et aucun `.keycloak.sh` n'est écrit.
3. **Démarrer une nouvelle instance** (image buildée en §1) avec sa propre configuration :
   `APP_TENANT_ID=tenant_b`, `DB_USERNAME=myrmacta_tenant_b` / `DB_PASSWORD` correspondant, un port
   dédié — `context-path` (`/tenant_b`) est déjà actif par défaut (§3). Avec les fichiers générés :
   ```bash
   docker compose -p myrmacta-tenant_b --env-file /etc/myrmacta/tenants/tenant_b.compose.env \
     -f docker/tenant/compose.tenant.yml up -d
   ```
4. **Ajouter le bloc reverse-proxy** de ce tenant (§3) : `Include` de `tenant_b.apache.conf` (et une
   seule fois de `proxy-headers.conf`) dans le VirtualHost HTTPS, puis recharger Apache.
5. **Si ce tenant a besoin de l'API machine-to-machine** (connecteurs, serveur MCP) : provisionner son
   client Keycloak `client_credentials` dédié (§7) — `tenant_b.keycloak.sh`, après
   `kcadm.sh config credentials …`. Le flux humain (BFF), lui, n'a besoin d'aucun provisioning
   Keycloak supplémentaire par tenant — voir §5.

L'isolation entre deux instances ainsi provisionnées (rôle PostgreSQL qui ne lit pas le schéma voisin,
jeton machine d'un autre tenant refusé) est vérifiée par `TenantInstancesIsolationIT`.

------

## 5. Keycloak en production

> **Sans Keycloak.** Une instance peut se connecter en direct à Microsoft Entra ID : suivre [ENTRA-ID.md](ENTRA-ID.md) à la
> place de ce paragraphe et du §6 (`provision-tenant.sh --entra`). L'API machine-to-machine (§7) reste alors coupée.

Le realm importé par `docker-compose.yml` ([`docker/keycloak/import/myrmacta-realm.json`](../../docker/keycloak/import/myrmacta-realm.json))
est explicitement un realm de **dev local** : `sslRequired: none`, secret client en clair
(`dev-secret-change-me`), utilisateur `demo`/`demo` pré-chargé. Ne jamais le réutiliser tel quel en
production — créer un realm dédié avec :

- **Un client BFF** (`standardFlowEnabled: true`, `publicClient: false`, secret généré) — un seul
  client suffit pour **tous** les tenants : son `redirectUris` / `post.logout.redirect.uris` en
  caractère joker (`https://votre-domaine.example/*`) couvre chaque préfixe `/tenant_x` sans
  provisioning Keycloak par tenant, le routage par chemin (§3) faisant déjà varier l'URL de callback.
- **Les 4 rôles réalm** consommés par l'UI/API Myrmacta : `TENANT_ADMIN`, `WORKFLOW_ADMIN`,
  `DOSSIER_MANAGER`, `DOSSIER_VIEWER` (voir le tableau de rôles de [docs/guides/GUIDE-UTILISATEUR.md](GUIDE-UTILISATEUR.md#0-rôles-et-navigation)
  pour ce que chacun débloque). Le rôle `API_SERVICE` est traité séparément — ce n'est pas un rôle
  attribué à un utilisateur humain, voir §7.
- **Deux protocol mappers sur le client BFF**, tous deux émis dans l'**ID token** (c'est lui que
  lit le BFF) : `realm_access.roles` (mapper *User Realm Role* — le mapper par défaut du scope
  `roles` ne l'émet que dans l'access token) et `tenant_id` (mapper *User Attribute* sur l'attribut
  utilisateur `tenant_id`). Sans `tenant_id` égal à l'`app.tenant.id` de l'instance,
  `TenantResolutionFilter` invalide la session et répond 403 ; sans les rôles, l'utilisateur est
  connecté sans aucun droit.
- **L'attribut utilisateur `tenant_id` déclaré dans le profil utilisateur** (Realm settings → User
  profile) avec vue/édition réservées à l'admin : sinon Keycloak 24+ ignore l'attribut (attributs
  non gérés désactivés), et s'il était éditable par l'utilisateur, celui-ci pourrait changer de
  tenant depuis la console de compte. Le realm dev
  ([`myrmacta-realm.json`](../../docker/keycloak/import/myrmacta-realm.json)) applique ces trois points.

------

## 6. Gérer les utilisateurs et leurs rôles

Myrmacta ne fournit **aucun écran de gestion des comptes** — toute création d'utilisateur ou
attribution de rôle se fait côté Keycloak (console admin ou API Admin Keycloak), jamais dans l'UI
Myrmacta elle-même. Mécanisme : l'ID token transmis au BFF porte les rôles dans la structure
**standard** Keycloak `realm_access.roles` ; `RealmAccessAuthoritiesMapper` les convertit en
autorités `ROLE_<nom>`, ce que l'API vérifie ensuite (`hasRole('TENANT_ADMIN')`, etc.). Keycloak
n'émet pas cette structure dans l'ID token par défaut : les mappers du client BFF (§5) sont requis.

**Comptes créés par FAS ou itsme (TODO §104).** Une première connexion par un fournisseur d'identité crée un compte
**sans `tenant_id` ni rôle** : Myrmacta le refuse (403) et ne l'inscrit pas dans l'annuaire des assignés. Pour le
valider, ouvrir ce compte dans la console (il porte le prénom et le nom transmis par le fournisseur, jamais le NRN),
poser l'attribut `tenant_id` (étape 4 ci-dessous) et ses rôles (étape 3). Un agent qui avait déjà un compte avec la même
adresse e-mail le relie lui-même à sa première connexion, en confirmant son mot de passe ; sans e-mail transmis par le
fournisseur, il relie FAS depuis sa console de compte (*Comptes liés*).

Procédure pour un nouvel utilisateur :

1. Console admin Keycloak → realm Myrmacta → **Users** → **Add user** (username, email).
2. Onglet **Credentials** → définir un mot de passe (décocher *Temporary* pour éviter un changement
   forcé, ou le laisser coché selon la politique du client).
3. Onglet **Role mapping** → **Assign role** → cocher un ou plusieurs des 4 rôles réalm (§5). Un
   utilisateur peut cumuler plusieurs rôles (ex. l'utilisateur `demo` du realm dev a
   `TENANT_ADMIN` + `WORKFLOW_ADMIN`).
4. Onglet **Details** → attribut **`tenant_id`** = l'`app.tenant.id` de l'instance qu'il utilise
   (ex. `tenant_a`) — sans lui, la connexion aboutit à un 403 (§5).
5. L'utilisateur peut se connecter dès son prochain login — pas de propagation différée côté
   Myrmacta, aucun cache de session à invalider.

**Droits fins par type de dossier (ACL `VIEW`/`EDIT`)** restent, eux, gérés **dans** Myrmacta
(`/admin/dossier-types`, voir §1 de [docs/guides/GUIDE-UTILISATEUR.md](GUIDE-UTILISATEUR.md)) — par `userId`, qui
est le `sub` Keycloak de l'utilisateur (visible dans la console admin Keycloak sur la fiche
utilisateur, ou via `GET /api/auth/me` une fois connecté).

------

## 7. Authentification machine-to-machine en production (connecteurs, serveur MCP)

`/api/m2m/**` (exécution de connecteur, serveur MCP) exige un JWT `Bearer` portant l'autorité
`API_SERVICE` et un claim `tenant_id` égal à l'`app.tenant.id` de l'instance appelée
(`M2mTenantValidationFilter`) — même garde d'appartenance que pour le flux humain, appliquée
différemment.

Deux décodeurs sont supportés (`app.security.m2m.*`, un seul actif à la fois) :

| Mécanisme | Variable | Portée |
|---|---|---|
| HMAC HS256 | `M2M_JWT_SECRET` | **dev/test uniquement** — refusé au démarrage hors profils `local`/`test` (D-43) |
| Émetteur OIDC réel | `OAUTH2_ISSUER_URI` | seul mécanisme valide en production |

Sans Keycloak (connexion directe à Entra ID), voir [ENTRA-ID.md §9](ENTRA-ID.md#9-appels-machine-et-mcp-facultatif).

Pour la production avec Keycloak, provisionner **un client Keycloak `client_credentials` dédié par tenant** (pas le
client BFF partagé) :

1. Créer le client : `serviceAccountsEnabled: true`, `standardFlowEnabled: false`,
   `clientAuthenticatorType: client-secret`.
2. Ajouter **deux protocol mappers non standard** sur ce client (le convertisseur M2M,
   `M2mJwtAuthoritiesConverter`, ne lit pas la même structure que le flux humain §6) :
   - un mapper **Hardcoded Claim** : nom `tenant_id`, valeur = l'identifiant de ce tenant, ajouté à
     l'access token — c'est ce qui rend ce client strictement scopé à un seul tenant ;
   - un mapper qui projette les rôles dans un claim **plat** nommé `roles` (type *User Realm Role*,
     *Token Claim Name* `roles`, *Multivalued* activé, ajouté à l'access token) — `realm_access.roles`
     (structure du flux humain) n'est **pas** lu par ce convertisseur.
3. Créer le rôle réalm `API_SERVICE` (absent de l'import dev, §5) et l'assigner au compte de service
   de ce client (**Service Account Roles**, pas **Role Mapping** utilisateur).
4. Récupérer un token pour tester :
   ```bash
   curl -s -X POST "https://keycloak.example/realms/myrmacta/protocol/openid-connect/token" \
     -d "grant_type=client_credentials" \
     -d "client_id=<client>" \
     -d "client_secret=<secret>"
   ```

En local, [docs/guides/GETTING-STARTED.md](GETTING-STARTED.md#12-serveur-mcp-outillage-agent-ia) documente le
raccourci HMAC (`M2M_JWT_SECRET`) — pratique pour tester sans Keycloak, mais à ne jamais reproduire
en production.

------

## 8. Scan antivirus des pièces jointes (ClamAV)

`AttachmentScanPort` (domaine, inchangé depuis `durcissement-donnees-sensibles`, PR #62) accepte
deux implémentations : `NoOpAttachmentScanAdapter` (défaut, toujours « clean ») ou
`ClamAvAttachmentScanAdapter`, qui parle au démon `clamd` en TCP natif (protocole `INSTREAM`).
Sélection par propriété, même idiome que `APP_STORAGE_TYPE` (§ci-dessus) :

```bash
APP_DOSSIER_ATTACHMENT_SCAN_TYPE=clamav
APP_DOSSIER_ATTACHMENT_SCAN_CLAMAV_HOST=clamav.internal
APP_DOSSIER_ATTACHMENT_SCAN_CLAMAV_PORT=3310
```

**`clamd` est un service externe déjà provisionné en production** — même modèle que
PostgreSQL (§4) ou Keycloak (§5) : l'application ne fait que s'y connecter, elle ne le
déploie pas. `docker-compose.yml` (profil `clamav`) ne couvre que le dev/démo local, pas la
prod.

Points à couvrir par l'opérateur qui provisionne `clamd` en prod (hors scope de ce dépôt, comme
le provisioning Keycloak §7 ci-dessous) :

- Dimensionnement mémoire : ~1,5-2 Go pour la base de signatures virales.
- Mise à jour des signatures (`freshclam`), en continu — pas un geste ponctuel au provisioning.
- **Alignement `clamd.conf` `StreamMaxLength` sur `spring.servlet.multipart.max-file-size`**
  (`APP_DOSSIER_ATTACHMENT_MAX_SIZE_MB`, défaut 25 Mo, `application.yml`) — si l'un est relevé
  sans l'autre, un fichier légitime dans la plage haute traverse `clamd` en fail-open
  (ci-dessous) sans être réellement scanné. Voir `docker/clamav/clamd.conf` pour l'équivalent
  dev/démo.
- Un seul `clamd` mutualisé entre tenants suffit (pas de sidecar par tenant) — `clamd` ne
  stocke aucune donnée tenant, le scan est un aller-retour bytes-in/verdict-out sans état.

**Résilience — fail-open assumé.** Si `clamd` est indisponible, en timeout, ou répond de façon
inattendue (y compris « taille de flux dépassée »), l'upload est **accepté** (pas de blocage sur
la panne d'un composant annexe) — la tentative est loggée et incrémente le compteur Micrometer
`myrmacta.attachment.scan.fail_open` (`/actuator/prometheus`, même mécanisme que
`observabilite`, PR #59). **Une panne `clamd` prolongée désactive donc le scan sans bloquer
personne** — surveiller ce compteur en prod (alerte sur une valeur non nulle et croissante) est
la seule façon de le détecter autrement qu'en lisant les logs requête par requête.

## 9. Portail externe (tiers sans compte)

Opt-in (TODO §68) : tant que `APP_PORTAL_ENABLED=false` (défaut), aucune route publique n'existe
— `/portal/**` et `/api/portal/**` exigent la session Keycloak comme le reste de l'application,
et un BPMN contenant une tâche externe est refusé au déploiement.

```bash
APP_PORTAL_ENABLED=true
APP_PORTAL_PUBLIC_BASE_URL=https://myrmacta.example.org/tenant-a
APP_PORTAL_DEFAULT_LINK_TTL=7d   # facultatif
APP_PORTAL_MAX_LINK_TTL=30d      # facultatif, plafond de ce que le BPMN peut demander
```

- **`APP_PORTAL_PUBLIC_BASE_URL` est obligatoire** (démarrage refusé sinon) : URL publique
  **absolue** de l'instance, **chemin du tenant compris** (§3), sans `?` ni `#`. Le serveur ne la
  reconstruit jamais à partir de l'en-tête `Host` (contrôlable par le client).
- **Reverse-proxy** : exposer `/<tenant>/portal/` et `/<tenant>/api/portal/` à internet comme le
  reste de l'instance. Le proxy **doit écraser** `X-Forwarded-For` (déjà requis §3) : la limite de
  30 requêtes par minute et par IP du portail s'appuie dessus. L'application ne lit
  `X-Forwarded-For` que si le pair TCP est dans `APP_SECURITY_HEADERS_TRUSTED_PROXY_CIDRS` (sinon
  le pair lui-même est le client) et n'en retient que l'entrée la plus à droite non fiable ;
  l'en-tête `Forwarded` n'est jamais utilisé pour cette limite (revue adversariale, C2). Quand un
  afflux de clients distincts remplit la table du limiteur (10 000 entrées), les nouveaux venus
  partagent un seau commun, les clients déjà suivis gardent leur quota. Ne pas journaliser l'en-tête
  `X-Portal-Token` si le proxy journalise des en-têtes (c'est le secret d'accès du tiers).
- **SMTP** : l'invitation part directement par le relais SMTP configuré (pas par l'outbox de
  notification, qui stockerait le lien en base). Le jeton n'existe en clair que dans l'e-mail ; la
  base ne conserve que son empreinte SHA-256.
- **Antivirus — à activer (§8)** : les pièces déposées par un tiers **anonyme** suivent la
  politique fail-open (risque accepté, D-PORTAL-SCAN). Sans `clamd`, ou pendant une panne, un
  fichier non scanné est accepté. Activer ClamAV sur tout tenant qui active le portail et
  surveiller `myrmacta.attachment.scan.fail_open`.
- **Métriques** : `myrmacta.portal.access.denied` (liens refusés ou limite atteinte — une hausse
  brutale signale une tentative d'énumération).
- **Données personnelles** : l'adresse du tiers et ses réponses sont supprimées avec le dossier
  par la purge (§ rétention / `purge_outbox`).
- Mono-réplique : la limite par IP est en mémoire de l'instance (pas de Redis, décision n° 13).

------

## 10. Signature électronique

Opt-in (TODO §72) : tant que `APP_SIGNATURE_PROVIDER=none` (défaut), aucune route de signature
n'existe et un BPMN contenant un bloc de signature est **refusé au déploiement**.

```bash
APP_SIGNATURE_PROVIDER=stub          # stub | yousign | docusign
APP_SIGNATURE_DEFAULT_DEADLINE=14d   # facultatif
APP_SIGNATURE_MAX_DEADLINE=90d       # facultatif, plafond de ce que le BPMN peut demander
```

- **Le `stub` ne produit aucune signature valable.** Il n'existe que pour développer et démontrer le
  parcours. Il ne démarre sans réglage que sous les profils `local` ou `test`. **Hors de ces profils
  (production comprise), il exige en plus la propriété `app.signature.stub.allow-outside-local=true`**,
  volontairement absente de tous les gabarits (`.env.example`, `application*.yml`) : ne l'activer que
  pour une recette ou une démonstration, jamais pour un usage réel. Le démarrage journalise un
  avertissement et la jauge `myrmacta.signature.stub.active` vaut 1 tant qu'il tourne — **alerter**
  si elle vaut 1 en production.
- **Signataires externes** : le portail doit être activé (§9), y compris `APP_PORTAL_PUBLIC_BASE_URL` ;
  le lien d'invitation est `<URL publique>/portal/#signature:<jeton>`. L'invitation part par le relais
  SMTP (cinq tentatives). Le jeton n'existe en clair que dans l'e-mail (empreinte SHA-256 en base, jamais
  journalisé) ; le portail répond toujours par le même 404 uniforme à un lien refusé.
- **Yousign et DocuSign** (`APP_SIGNATURE_PROVIDER=yousign` ou `docusign`, TODO §109) : une seule
  instance activée du connecteur `signature`. Les secrets sont des champs de cette instance, pas des
  variables d'environnement. Yousign : environnement `sandbox` ou `production`, clé d'API, webhook
  `YOUSIGN_HMAC` (corps brut, idempotence `event_id`). DocuSign : même choix d'environnement, clé
  d'intégration, identifiant de l'utilisateur impersonné, clé privée RSA (PEM), compte facultatif,
  webhook `DOCUSIGN_HMAC` (HMAC Base64, en-têtes `X-DocuSign-Signature-N`). Le signataire ouvre le
  lien Myrmacta, puis est envoyé chez le fournisseur. L'URL de retour DocuSign est
  `<URL publique du portail>/portal/`, sans jeton. Le webhook enregistre l'issue ; le répartiteur
  télécharge le PDF signé et la preuve. Les appels sortants ne vont que vers les hôtes du fournisseur
  choisi.
- **Garde du stub** : le profil `test` est réservé aux tests automatisés ; ne jamais nommer ainsi un environnement
  de recette (il démarrerait le stub sans le second drapeau). L'e-mail d'invitation et les PDF portent la mention
  « SIMULATION » ; les PDF ont en plus la métadonnée `Subject`/`Keywords` et sont protégés contre la modification.
- **Callback fournisseur** : atomique (une seule transaction) ; une référence encore inconnue répond **503** sans
  mémoriser la clé d'idempotence — le fournisseur rejoue avec la même clé. Bornes revérifiées à l'exécution :
  nombre de signataires (`max-signers`) et échéance (`APP_SIGNATURE_MAX_DEADLINE`) ; deux renvois d'invitation
  au même signataire sont espacés d'au moins `app.signature.send.resend-min-interval` (1 minute).
- **Reprise** : les issues sont reprises par un répartiteur à nouvelle tentative (20 essais) ; les
  demandes expirent à l'échéance (tâche planifiée toutes les 15 minutes).
- **Métriques** : `myrmacta.signature.requests`, `.outcomes`, `.dispatch.retries` / `.dispatch.gave_up`
  (reprises abandonnées : à alerter), `.callbacks.rejected`, et la jauge `myrmacta.signature.stub.active`.
- **Données personnelles** : demandes, signataires (adresses), documents signés et preuves sont
  supprimés avec le dossier par la purge.

### Signature par carte eID (TODO §138)

Fournisseur `eid` : le signataire signe avec sa carte eID belge, sans agent propre à Myrmacta sur son poste.
La carte se lit par le pont navigateur Web eID ; à défaut, le signataire signe hors de
Myrmacta et téléverse le PDF. Une seule instance active, comme les autres fournisseurs. Le parcours est décrit
dans `docs/specs/30-signature-electronique.md`.

```bash
APP_SIGNATURE_PROVIDER=eid
APP_SIGNATURE_EID_TRUST_ANCHORS_FILE=/chemin/absolu/autorites-eid.pem   # obligatoire avec eid
```

> **Téléversement : désactivé par défaut, à n'activer qu'en connaissance de cause.**
> `APP_SIGNATURE_EID_UPLOAD_ENABLED` vaut `false`. Tant qu'il est faux, les points `signed-document` répondent 409
> (`SIGNED_UPLOAD_DISABLED`) et **un signataire sans pont ne peut pas signer** : la signature dans la page est alors le
> seul parcours. Une instance qui n'a ni pont autorisé ni téléversement activé refuse de démarrer.
>
> Activé, le téléversement n'est pas tenu pour sûr face à un signataire malveillant : des revues de clôture ont trouvé
> deux contournements non corrigés (voir le §138, « Limites connues »). L'exploitant qui l'active accepte donc qu'un PDF
> téléversé ne soit pas vérifié de façon garantie, et doit le faire recetter avec de vrais outils de signature avant tout
> usage. Le contrôle peut aussi refuser à tort des PDF d'outils réels (signature visible sur une zone non vide, page
> tournée, PDF balisé, champ vide ajouté par l'outil). Un avertissement est journalisé au démarrage.

#### Prérequis (vérifiés par la recette du 2026-11-18, issue #98)

**Côté serveur (exploitant).**

| Prérequis | Détail |
|---|---|
| `APP_SIGNATURE_PROVIDER=eid` | un seul fournisseur actif par instance |
| `APP_SIGNATURE_EID_BRIDGES=web-eid` | valeur par défaut : BeIDConnect ne fonctionne pas sur un domaine Myrmacta (voir ci-dessous) |
| HTTPS réel | Web eID refuse une page en HTTP, `http://localhost` compris ; certificat reconnu par le navigateur du signataire |
| Fichier PEM des autorités | racines **et** intermédiaires « Citizen CA » (Web eID ne rend que le certificat du signataire) |
| Sortie HTTP vers l'OCSP et les CRL | adresses lues dans les certificats : `ocsp.eidpki.belgium.be`, `crl.eidpki.belgium.be` (cartes récentes), `ocsp.eid.belgium.be`, `crl.eid.belgium.be` (cartes plus anciennes) |
| Portail (signataires externes) | `APP_PORTAL_ENABLED=true`, `APP_PORTAL_PUBLIC_BASE_URL` en `https://` |

**Côté poste du signataire (agent ou tiers).**

| Prérequis | Détail |
|---|---|
| Lecteur de carte à puce | lecteur USB ordinaire (PIN saisi dans la fenêtre de Web eID) ou lecteur à clavier |
| Logiciel eID belge (middleware) | fournit le module PKCS#11 (`beidpkcs11.dll` sous Windows) par lequel Web eID atteint la carte |
| Web eID 2.x | installateur unique (web-eid.eu) : application native + extension Chrome, Edge et Firefox, **à activer** dans le navigateur ; sans droits d'administration particuliers pour l'usage |
| Navigateur | Chrome, Edge, Firefox ; Brave fonctionne avec l'extension Web eID du Chrome Web Store (recetté, hors support officiel de Web eID) ; Safari via l'App Store (macOS 14+) |

Pour un parc d'agents, l'informatique de la commune déploie le logiciel eID et Web eID comme tout logiciel (MSI),
puis active l'extension par stratégie de navigateur.

**Déroulé vu du signataire : deux fenêtres Web eID.** Le protocole de Web eID se fait en deux appels : la page
demande d'abord le certificat de signature (première fenêtre : choix du certificat), le serveur calcule alors le
condensé PAdES, qui inclut ce certificat, puis la page demande la signature (seconde fenêtre : le certificat est
réaffiché, saisie du PIN). Ce double affichage est attendu : le serveur ne peut pas préparer le condensé sans le
certificat. Le PIN reste dans le logiciel Web eID ; la page ne le voit pas.

**Pourquoi pas BeIDConnect.** L'extension BeIDConnect publiée dans les boutiques (1.0.7) n'injecte son script que sur
`*.belgium.be`, `*.fgov.be` et quelques domaines fédéraux : sur le domaine d'une commune, la page ne détecte aucun
logiciel, quel que soit le navigateur (constat de recette, voir le §138). BeIDConnect est donc abandonné au profit
de Web eID, et n'est plus proposé par défaut. Le code du pont reste en place : `beidconnect` ne sert à rien tant que
BOSA n'ouvre pas son extension. Ses sources publiques (`Fedict/fts-beidconnect`)
autorisent tous les sites : elles ne reflètent pas le build publié.

- **Autorités de confiance (obligatoire).** Le fichier PEM contient, à la suite, les racines belges et les
  autorités intermédiaires (« Citizen CA ») que l'exploitant accepte. Myrmacta n'embarque aucun certificat et ne
  télécharge aucune autorité depuis une URL de certificat. Les intermédiaires doivent figurer dans ce fichier :
  Web eID ne rend que le certificat du signataire. Jeu recetté : Belgium Root CA4 + Citizen CA 201809 (cartes RSA)
  et Belgium Root CA6 + Citizen CA 202408 (cartes ECDSA P-384). Ces certificats se téléchargent aux adresses
  inscrites dans les certificats de la carte (`http://certs.eid.belgium.be/belgiumrca4.crt`,
  `http://certs.eid.belgium.be/citizen201809.crt`, `http://crt.eidpki.belgium.be/eid/brca6.crt`,
  `http://crt.eidpki.belgium.be/eid/eidc202408.crt`) ; comparer leur empreinte avec la copie lue sur une carte, et
  ajouter les nouvelles « Citizen CA » au fil de leur émission. Sans fichier lisible qui contient au moins un
  certificat, l'instance refuse de démarrer.
- **Ponts navigateur.** `APP_SIGNATURE_EID_BRIDGES` (défaut `web-eid`) donne les ponts proposés dans la page, dans
  cet ordre ; `beidconnect` est encore reconnu mais inutile hors des domaines fédéraux. Liste vide : signature dans la
  page non offerte. Valeur inconnue : démarrage refusé. Sans pont autorisé, le téléversement doit être activé, sinon
  démarrage refusé.

  | | Web eID | BeIDConnect |
  |---|---|---|
  | À installer | extension du navigateur, application native **et** logiciel eID belge | extension du navigateur et application native ; pas de logiciel eID |
  | Sites acceptés | tous, en HTTPS réel | **domaines fédéraux seulement** (extension publiée 1.0.7) : inutilisable pour Myrmacta |
  | Saisie du PIN | dans la fenêtre du logiciel Web eID, hors de la page | sur un lecteur à clavier ; sinon dans la page |

- **PIN saisi dans la page.** Le PIN n'est jamais envoyé au serveur ni conservé. Avec le défaut (`web-eid`), la page
  ne demande jamais le PIN. Seul `beidconnect` sur un lecteur ordinaire la ferait demander le PIN, le passer à
  l'extension et le garder en mémoire le temps de l'appel.
- **HTTPS réel.** Le portail doit être servi en HTTPS réel pour que la carte soit utilisable (Web eID l'exige) ;
  une page ouverte en HTTP affiche un message de connexion sécurisée à la place.
- **Révocation.** Une fois la chaîne du certificat vérifiée, Myrmacta interroge son état de révocation (OCSP, sinon
  CRL) à l'adresse inscrite dans le certificat. **Autorisez ces appels HTTP sortants** dans le pare-feu. Ils ne
  suivent aucune redirection ; les adresses de boucle locale et les plages privées sont refusées. Délai total :
  `APP_SIGNATURE_EID_REVOCATION_TIMEOUT` (la connexion est bornée à 5 s). La même taille maximale,
  `APP_SIGNATURE_EID_REVOCATION_MAX_RESPONSE_BYTES` (1 Mio par défaut), s'applique à une réponse OCSP et à une
  CRL : une CRL plus grosse est refusée. Tailles relevées le 2026-11-18 : CRL de Citizen CA 202408 environ 630 Ko,
  de Citizen CA 201809 environ 3,3 Mo (au-delà du défaut). Myrmacta demande d'abord l'OCSP, qui a répondu pendant
  la recette ; la CRL n'est qu'un repli. Pour que ce repli fonctionne avec les cartes anciennes, relevez le plafond
  à 4 Mio au moins. La révocation est obtenue en ligne seulement. Révocation injoignable : la signature
  est refusée, le signataire réessaie.
- **Horodatage (facultatif).** Par défaut, ni horodatage ni TSA. Pour en activer un, renseignez
  `APP_SIGNATURE_EID_TSA_URL` (http ou https) : le document final reçoit un horodatage RFC 3161 et, quand les
  données de validation sont complètes, une extension au niveau long terme. TSA injoignable ou réponse refusée :
  le répartiteur reprend (20 essais par défaut) ; à l'avant-dernière tentative, le document part sans
  horodatage, et la preuve le dit.
  **Attention :** le fichier d'autorités sert aussi à l'horodatage. Y ajouter la racine d'une autorité
  d'horodatage élargit donc la confiance accordée aux certificats des signataires. La TSA fédérale réserve son
  service à un usage non commercial, sans engagement de disponibilité : elle n'est pas une valeur par défaut, et
  son usage doit être validé avant toute mise en production.
- **Taille (téléversement activé seulement).** `APP_SIGNATURE_EID_MAX_UPLOAD_BYTES` vaut par défaut `app.signature.max-document-bytes` plus 2 Mio
  (22 Mio avec le défaut de 20 Mio). La limite multipart globale (`APP_DOSSIER_ATTACHMENT_MAX_SIZE_MB`, 25 Mo)
  s'applique avant.
- **Recette.** Le 2026-11-18 (issue #98), une vraie carte récente (ECDSA P-384) a signé par Web eID dans Edge et
  Brave, côté agent (« Mes signatures ») : signatures acceptées, `QES`, révocation par OCSP. Côté portail, le
  parcours complet a été joué avec la même carte et s'est conclu par le refus attendu (`DUPLICATE_SIGNER`, une carte
  ne signe qu'une fois un document). Recette close le 2026-11-20 (§138) ; n'ont pas été recettés : une signature de portail acceptée (seconde carte), carte
  ancienne (RSA), Chrome et Firefox, lecteur à clavier, horodatage, ouverture du PDF final dans Adobe Acrobat Reader. Avant un usage réel sur une
  nouvelle instance, signez une demande de test et contrôlez la preuve produite.

| Variable | Défaut | Rôle |
|---|---|---|
| `APP_SIGNATURE_EID_TRUST_ANCHORS_FILE` | vide (obligatoire avec `eid`) | fichier PEM des autorités de confiance |
| `APP_SIGNATURE_EID_BRIDGES` | `web-eid` | ponts proposés dans la page, dans l'ordre d'essai |
| `APP_SIGNATURE_EID_UPLOAD_ENABLED` | `false` | active le téléversement d'un PDF signé hors de Myrmacta (voir l'encadré) |
| `APP_SIGNATURE_EID_MAX_UPLOAD_BYTES` | 0 : `max-document-bytes` + 2 Mio | taille maximale d'un PDF signé téléversé |
| `APP_SIGNATURE_EID_REVOCATION_TIMEOUT` | `10s` | délai total de l'appel de révocation |
| `APP_SIGNATURE_EID_REVOCATION_MAX_RESPONSE_BYTES` | `1048576` | taille maximale d'une réponse OCSP ou d'une CRL |
| `APP_SIGNATURE_EID_TSA_URL` | vide (pas d'horodatage) | adresse de la TSA RFC 3161 |
| `APP_SIGNATURE_EID_TSA_TIMEOUT` | `10s` | délai total de l'appel à la TSA, corps compris |
| `APP_SIGNATURE_EID_TSA_MAX_RESPONSE_BYTES` | `65536` | taille maximale de la réponse de la TSA |

------

## 11. Plusieurs répliques d'un même tenant et déploiement progressif (TODO §79)

Le modèle reste **1 instance = 1 tenant**, mais deux pods du même tenant coexistent dès qu'on fait un **déploiement progressif**
(rolling update) ou qu'on scale à plusieurs répliques. Les tâches planifiées (`@Scheduled`) tournent alors des deux côtés. Chacune
est sûre si elle **prend** son unité de travail avant d'agir (UPDATE conditionnel en base, sans Redis ni verrou externe) :

| Tâche | Garantie avec deux exécutants |
|---|---|
| Relais outbox des notifications (e-mail, webhook, navigateur) et relais outbox workflow | une ligne n'est traitée que par l'exécutant qui l'a prise ; bail de 5 min (exécutant mort ⇒ reprise) |
| Alertes SLA | la transition d'état est prise avant la mise en file de l'alerte : une seule alerte par transition |
| Invitations du portail | le lien est pris avant l'envoi (bail de 5 min) : le tiers ne reçoit pas deux e-mails |
| Déclencheurs cron (`scheduler`, `batch-import`) | le créneau est pris avant le déclenchement : un seul dossier / import par échéance |
| Export BI | l'horloge d'export avance par compare-and-set au commit : un seul jeu de fichiers catalogué |
| Réconciliation des liens `RESERVED` | prise du lien (bail de 2 min) ; un lien dont le process a démarré n'est jamais abandonné |
| Purge, rétention, signature (invitations, expiration, distribution), expiration des liens portail | déjà protégés par claim, version ou contrainte en base |

**Ce qui n'est pas distribué** (volontairement, pas de Redis, décision n° 13/14) : le flux **SSE** (un pod ne pousse qu'aux utilisateurs
connectés *à lui* ; l'historique de la boîte de réception reste exact), la **limite de débit par IP**, et la **session** de l'application.
Kafka garantit « au moins une fois » : un *rebalance* peut rejouer des messages non validés (pas d'idempotence par message à ce jour).
Les **webhooks sortants** portent l'`outboxId` dans l'enveloppe : le destinataire peut dédupliquer.

Réglages liés : les envois SMTP ont des **délais** (`MAIL_SMTP_CONNECTION_TIMEOUT_MS` 10 s, `MAIL_SMTP_READ_TIMEOUT_MS` 30 s,
`MAIL_SMTP_WRITE_TIMEOUT_MS` 30 s) — sans eux un serveur muet bloquerait un exécutant au-delà du bail de ses lignes. À l'arrêt, les tâches planifiées en cours se terminent
(`APP_SCHEDULING_SHUTDOWN_WAIT`, 30 s) : prévoyez un délai de grâce du pod au moins égal.

Conséquence en cas de crash d'un pod entre la prise et l'effet : l'unité est reprise à l'échéance du bail (notifications, outbox workflow,
portail, réconciliation) ; un créneau cron est en revanche **au plus une fois** (un déclenchement qui *échoue* est rendu et réessayé ;
un pod qui meurt entre la prise et le déclenchement perd ce créneau).

------

## 12. Recherche sur champs dynamiques — migration `jsonb` (TODO §81)

La migration `030-dossier-fields-jsonb` convertit `dossier.fields` de `json` en `jsonb` et crée l'index GIN `idx_dossier_fields_gin`
(`jsonb_path_ops`). Elle **réécrit la table `dossier`** (verrou exclusif le temps de la conversion) : à planifier hors pic sur un gros
volume (compter quelques secondes par centaine de milliers de dossiers). PostgreSQL seulement ; le retour arrière est fourni
(`rollback`). Pré-contrôle conseillé : `jsonb` refuse le caractère NUL (`\u0000`), que `json` acceptait — `select 1 from dossier where fields::text like '%\\u0000%'` doit ne rien renvoyer. Sur H2 (tests), la recherche sur champ dynamique est refusée (400). Pour rejouer les tests PostgreSQL sans Docker :
`MYRMACTA_TEST_PG_URL=jdbc:postgresql://hôte:port/base MYRMACTA_TEST_PG_USER=… ./mvnw verify`.

------

## 13. Écritures de configuration par MCP : brouillons, publication, environnement (TODO §82)

| Variable | Effet |
|---|---|
| `APP_ENVIRONMENT` | `local`, `staging` ou `production` (défaut **`production`**). Une valeur inconnue empêche le démarrage. |
| `M2M_TRUSTED_CLIENT_IDS` | **Obligatoire** hors `local` dès que la chaîne M2M est active (`OAUTH2_ISSUER_URI` ou `M2M_JWT_SECRET`) : sinon tout porteur d'un JWT M2M valide est administrateur de fait (A3-M2). |
| `APP_MCP_PUBLICATION_MODE` | `draft` (défaut) : un agent écrit un brouillon, un humain publie. `direct` : publication sans relecture — **refusé au démarrage en production**. |
| `APP_DRAFTS_RETENTION_DAYS` | Brouillons d'agent/assistant non modifiés depuis N jours : purgés (défaut 30 ; 0 = jamais). Les brouillons de l'éditeur ne sont jamais purgés. |

La migration 031 ajoute la provenance aux brouillons et crée le journal `config_publication` (additif, retour arrière fourni). **Mise à jour d'un
déploiement existant** : renseigner `APP_ENVIRONMENT` (sans lui, le défaut `production` impose l'allowlist M2M et interdit `direct`) et, si un
agent déployait directement, prévenir ses opérateurs : ses écrans de déploiement répondent désormais « brouillon en attente de publication ».

------

## 14. Promouvoir la configuration de la recette vers la production (TODO §83, §117)

Procédure type (rôle TENANT_ADMIN des deux côtés) :

1. Recette : *Admin → Promotion → Télécharger le bundle* (ou `GET /api/admin/configuration/export?sourceLabel=recette`). Versionnez le ZIP (ou son contenu) dans Git.
2. Production : *Planifier* le bundle (`POST /api/admin/configuration/plan`, multipart `file` + `parameters` JSON optionnel) et relisez le plan.
3. *Appliquer* (`POST /api/admin/configuration/apply`, mêmes parties + `secrets` JSON `{nomConnecteur: {champ: valeur}}` pour les créations + `expectedBundleSha256` du plan relu).
   Les secrets ne sont jamais écrits dans le bundle ni dans le journal ; transmettez-les par TLS.
4. Publiez les brouillons BPMN/DMN déposés (*Admin → Brouillons*) et activez les templates importés en brouillon (*Admin → Templates*).
   Relancez l'import tant que des artefacts restent *Bloqués* par une dépendance. Activez les connecteurs après relecture de leurs adresses.
   Ajoutez les membres des groupes créés : ils ne voyagent pas.
   Le groupe de l'IdP d'un groupe peut être un paramètre (`{{idp_compta}}`), comme une adresse de connecteur.
   Bundle au format 2 depuis #279 : une instance antérieure le refuse, et l'instance courante lit toujours le format 1.

Intégrité : chaque fichier porte son SHA-256 dans `manifest.json` (altération détectée) ; le bundle **n'est pas signé**. Limites : 2 000 artefacts, 12 Mio par fichier, 50 Mio au total ;
la taille d'envoi reste plafonnée par `spring.servlet.multipart.max-file-size`. La migration 032 crée le journal `config_import` (additif, retour arrière fourni). Un import ne retire jamais
une clé de configuration d'un connecteur existant (fusion) et ne change pas son état activé.

------

## 18. Base de données — PostgreSQL géré uniquement

La production utilise un **PostgreSQL géré** (schéma et rôle par tenant, §4). Le mode « base embarquée
persistante » (`-Pembedded-db`, profil Spring `embedded-db`, voir GETTING-STARTED §18) est réservé aux
démos/QA : il n'est **pas** dans le jar construit sans ce profil (la CI le vérifie avec
`scripts/check-no-embedded-db-in-jar.sh`), et l'application refuse de démarrer si `embedded-db` est
combiné à un profil `prod`/`production` ou si `APP_ENVIRONMENT` est absent ou vaut `production`. Ne jamais publier l'image construite avec
`--build-arg MAVEN_PROFILES=embedded-db` comme image de production.

### Migration 047 (calendrier) — dates de l'ancienne colonne `holidays`

Le changeset 047 convertit `tenant_calendar.holidays` via `btrim(d)::date`. Les écritures de §120 validaient déjà
ces dates (`LocalDate.parse`), donc un échec est improbable. Sur un jeu réel antérieur à §120, vérifier avant
déploiement qu'aucune valeur ne ferait échouer le cast — sinon le démarrage est bloqué.

## 21. Calendrier du tenant — journaux HTTP (TODO §124)

Ne **pas** passer `org.apache.hc` ni `org.apache.http` en `DEBUG` (ni `TRACE`) en exploitation. À ce niveau, la
bibliothèque HTTP journalise la ligne de requête, donc l'URL secrète d'une source ICS (`D-CAL-LOG-HC`).
`application.yml` fixe ces loggers à `WARN` ; un test de configuration le vérifie.

## 22. Overlays WebAssembly signés (§163, §197)

Les overlays étendent une instance par du code signé et confiné ([spec 51](../specs/51-overlays.md)) : désactivés par
défaut, ils ne s'installent que par le répertoire de l'opérateur — **jamais par une requête** (D-OVERLAY-ADMIN). La
signature dit **qui assume** le code ; le confinement (mémoire, délai, dépôts, imports) vient du runtime. L'opérateur
signe avec **sa propre clé** : Myrmacta ne distribue aucune clé et n'exige pas d'expiration (§197).

### Activer et installer

1. Créer le répertoire des paquets, un dossier par overlay nommé d'après son identifiant :
   `APP_OVERLAYS_DIRECTORY=/var/lib/myrmacta/overlays` (montage de configuration ; la racine peut être un lien). Chaque
   dossier contient `overlay.json`, `overlay.wasm`, `overlay.sig`, avec par exemple :

   ```json
   {
     "id": "tri-zip",
     "version": "1.0.0",
     "apiVersion": 1,
     "signer": "acme",
     "wasmSha256": "empreinte sha-256 du module, 64 caractères hexadécimaux minuscules",
     "description": "Tri des pièces d'un dossier (facultatif, 200 caractères au plus)",
     "limits": {
       "memoryPages": 1024,
       "timeoutMillis": 10000,
       "maxInputBytes": 16777216,
       "maxDeposits": 200,
       "maxDepositBytes": 67108864,
       "maxResultBytes": 65536
     }
   }
   ```

   `wasmSha256` est l'empreinte SHA-256 **des octets exacts** du module. Linux ou macOS : `sha256sum overlay.wasm` ;
   Windows (PowerShell) : `(Get-FileHash -Algorithm SHA256 overlay.wasm).Hash.ToLower()`. Les six champs de `limits`
   vont ensemble et sont facultatifs (sans `limits`, le paquet demande les plafonds par défaut — refusé sur une
   instance dont le plafond est en dessous).
2. Créer une paire de clés hors du serveur, hors du dépôt, hors du répertoire des overlays :
   `scripts/overlay-sign.sh keygen /chemin/sur/le/poste/acme.key` — le fichier est créé avec les droits `0600` dès la
   création (quel que soit l'umask), jamais écrasé — même à travers un lien symbolique —, la clé privée jamais
   affichée ; la **clé publique** s'affiche sur la sortie standard. L'outil refuse tout chemin dont le vrai dossier
   est dans un dépôt git (dossier ou fichier `.git` : dépôt, worktree, sous-module). Il ne connaît pas le répertoire
   des overlays : garder la clé hors de ce répertoire est une consigne de l'opérateur — `sign` la vérifie à chaque
   signature (refus si le chemin réel de la clé est dans le dossier du paquet **ou dans son parent, le répertoire des
   overlays**). Arborescence qui fonctionne : la clé dans son dossier à elle, les paquets dans un autre.

   ```text
   /home/operateur/
   ├── cles/                      ← la clé privée (acme.key, acme.key.pub), hors du dépôt et des paquets
   └── paquets/
       └── overlays/              ← APP_OVERLAYS_DIRECTORY
           └── tri-zip/           ← un dossier par overlay
   ```

   Refusé, par exemple : `/home/operateur/paquets/overlays/cles/acme.key` ou
   `/home/operateur/paquets/overlays/tri-zip/acme.key` — le dossier parent du paquet est `overlays/`, et tout chemin
   dans le répertoire des overlays (même un sous-dossier `cles/`) est refusé par `sign`. En revanche
   `/home/operateur/paquets/cles/acme.key`, à côté du répertoire des overlays, fonctionne.
   Prérequis : JDK 17+ (`JAVA_HOME` ou `PATH`), aucune autre dépendance. Sous Windows : Git Bash ou WSL, ou
   `java scripts/OverlaySign.java keygen …` en direct (le fichier de clé n'a pas de droits POSIX : le restreindre
   avec `icacls`).
3. Déclarer la clé de confiance dans l'environnement de l'instance :
   `APP_OVERLAYS_TRUSTED_KEYS_0_ID=acme`, `APP_OVERLAYS_TRUSTED_KEYS_0_PUBLIC_KEY=<sortie de keygen>`.
4. Signer le paquet examiné : `scripts/overlay-sign.sh sign /chemin/acme.key <dossier-overlay>` — l'outil vérifie
   l'empreinte du module avant de signer, affiche un résumé du paquet sur l'erreur standard (identifiant, version,
   signataire, empreinte, plafonds demandés — à relire avant de signer, nettoyé de tout caractère de contrôle ou de
   format) puis écrit `overlay.sig` ; les fichiers du paquet sont traités comme hostiles (liens et fichiers non
   réguliers refusés, tailles contrôlées avant lecture, échappement `\uXXXX` refusé : un champ ainsi écrit change de
   sens sans changer d'octets affichés) et un `overlay.sig` existant n'est jamais écrasé (le supprimer pour re-signer).
   Le fichier écrit est une donnée publique : `rw-r--r--` sous POSIX, lisible par l'instance quel que soit l'utilisateur
   qui dépose le paquet, sans réglage.
5. Poser le dossier dans `APP_OVERLAYS_DIRECTORY` et activer : `APP_OVERLAYS_ENABLED=true`. Activé sans répertoire ou
   sans clé de confiance, l'instance **refuse de démarrer** ; un paquet refusé (signature, révocation, empreinte,
   plafonds) est journalisé par son nom de dossier et son code, sans bloquer les autres ni le démarrage.
6. Vérifier : `GET /api/overlays` (administrateur du tenant) rend `enabled`, les overlays chargés (manifeste, plafonds)
   et les révocations ; `POST /api/overlays/rescan` relit le répertoire sans redémarrer.

Chargé, un overlay n'est jamais remplacé en place : une mise à jour = `DELETE /api/overlays/{id}` (ou suppression du
dossier) puis rescan. Un module dont une fonction ne peut pas être compilée en bytecode JVM est refusé au chargement
(`FUNCTION_TOO_LARGE`) : l'interpréteur n'est jamais utilisé (§197).

### Rotation d'une clé

Vérifié de bout en bout, redémarrage final compris. Un overlay chargé n'est jamais remplacé en place : re-signer le
paquet puis rescan **ne suffit pas** (le paquet est refusé `ALREADY_LOADED` et l'ancien chargement reste en place,
signé par l'ancienne clé). L'ordre qui fonctionne :

1. Sur le poste de signature : `keygen` une nouvelle clé — **sous un nouvel identifiant** : la révocation suit
   l'identifiant de la clé et survit aux redémarrages, une nouvelle clé qui réutilise un identifiant révoqué reste
   révoquée — puis la déclarer en plus de l'ancienne (`APP_OVERLAYS_TRUSTED_KEYS_1_ID=acme-2027`, `…_PUBLIC_KEY`) et
   redémarrer.
2. Re-signer les paquets avec la nouvelle clé (le champ `signer` du manifeste prend le nouvel identifiant) : supprimer
   l'ancien `overlay.sig` du dossier (jamais écrasé) puis signer.
3. Révoquer l'ancienne clé : `POST /api/overlays/revocations {"kind":"key","value":"acme"}` — persistée en base,
   retrait des overlays qu'elle avait signés — puis `POST /api/overlays/rescan` : les paquets re-signés se chargent.
   Entre la révocation et le rescan, l'overlay n'est pas disponible : faire la rotation hors appel, ou accepter que
   les appels de cet overlay échouent le temps du rescan.
4. Retirer l'ancienne clé de la configuration au redémarrage suivant, **en renumérotant la clé conservée** : les
   indices commencent à 0 et ne laissent pas de trou (`_0_`, `_1_`, …). Après la suppression de l'ancienne
   `APP_OVERLAYS_TRUSTED_KEYS_0_*`, renommer la nouvelle `APP_OVERLAYS_TRUSTED_KEYS_1_*` en `…_0_*` — laisser la
   configuration sur la seule `…_1_*` fait **refuser le démarrage** (`app.overlays.trusted-keys needs at least one
   key when app.overlays.enabled=true`, vérifié) : la clé d'indice 0 est requise. L'instance démarre alors sans
   l'ancienne clé (vérifié) et la révocation reste en base, où elle continue de s'appliquer.

### Révocation

- Une clé (`kind: key`, identifiant d'une clé de confiance) ou une empreinte de module (`kind: hash`, SHA-256) révoquée
  refuse tout paquet qui en dépend, au démarrage comme à chaque rescan ; la révocation persiste en base (ajout seulement).
- **Plusieurs nœuds** : la révocation ne retire de la mémoire que le nœud qui la reçoit ; lancer `rescan` sur chaque
  nœud (ou les redémarrer). Le retrait durable d'un paquet reste la suppression de son dossier.
- Une révocation attend la fin d'un rescan en cours ; les appels déjà en cours vont à leur terme.

### Dimensionnement mémoire et refus `BUSY`

La mémoire de l'invité est du tas Java de l'instance : dimensionner le tas pour `max-concurrent` × plafond mémoire,
plus le pic d'environ trois fois l'entrée (copies). Le plafond par défaut (64 Mio, 10 s, 2 appels simultanés dont 1 par
overlay) est volontairement bas ; les plafonds d'un appel sont demandés par le manifeste et refusés au-dessus des
`APP_OVERLAYS_CEILING_*` de l'instance. Au-delà des créneaux, un appel est refusé tout de suite (`BUSY`, sans file
d'attente) : la brique BPMN en fait un incident rejouable — sous charge, relever `APP_OVERLAYS_MAX_CONCURRENT*`
(le compteur par identifiant survit au retrait et au rechargement).

### Ce que la spec ne garantit pas

Performances, plafonds fixés par l'opérateur : l'API hôte v1 est figée (§197), pas les plafonds ni les temps de réponse.

## Ce qui n'est pas (encore) couvert par ce guide

- **Démarrage de l'instance et bloc reverse-proxy** : générés pour Docker Compose et Apache
  (`--instance-dir`, §4). Un autre environnement (systemd, Kubernetes, nginx) reprend les mêmes
  fichiers d'environnement ; pas de chart Helm.
- **Provisioning Keycloak** : le client machine-to-machine de chaque tenant est scripté (§4, §7) ; le
  realm de production et son client BFF partagé (§5) restent une procédure manuelle, faite une fois.
- **Provisioning `clamd`** (dimensionnement, mise à jour des signatures, éventuelle HA, §8) reste
  une procédure manuelle — hors scope du lot `scan-antivirus-clamav` (D-AV-CLAMAV-PROD-TOPO).
- **Sauvegarde/restauration PostgreSQL par schéma et stratégie de montée de version** ne sont pas
  documentées ici — à traiter comme toute décision technique ouverte du projet plutôt qu'improvisées
  à la première mise en production.
- **Canal email (SMTP)** — voir §6 de [docs/guides/GETTING-STARTED.md](GETTING-STARTED.md).

------

## Pour aller plus loin

- Modèle multi-tenant détaillé : [docs/specs/02-multi-tenant.md](../specs/02-multi-tenant.md)
- Authentification, BFF, machine-to-machine : [docs/specs/03-authentification.md](../specs/03-authentification.md)
- Autorisation et conformité : [docs/specs/12-autorisation-conformite.md](../specs/12-autorisation-conformite.md)
- Décisions et suivi (provisioning tenant, points 31/41 : livré via le lot `provisioning-tenant`) : [registre des décisions](../decisions/README.md) ; prochaines évolutions : [ROADMAP.md](../../ROADMAP.md)
- Prise en main de l'UI : [docs/guides/GUIDE-UTILISATEUR.md](GUIDE-UTILISATEUR.md)

## 15. Assistant de conception IA (TODO §86)

L'écran *Admin → Assistant* est **désactivé par défaut** : sans configuration, aucune requête ne sort de l'instance.

| Variable | Rôle |
|---|---|
| `APP_ASSISTANT_ENABLED` | `true` pour l'activer (démarrage refusé sans clé) |
| `APP_ASSISTANT_API_KEY` | clé du fournisseur de modèle — **secret serveur**, jamais envoyée au navigateur ni journalisée |
| `APP_ASSISTANT_BASE_URL` | point d'accès (défaut API Anthropic) ; **https obligatoire** hors boucle locale ; permet une passerelle d'entreprise ou une région d'hébergement |
| `APP_ASSISTANT_MODEL` | modèle utilisé |
| `APP_ASSISTANT_RETENTION_DAYS` | durée de conservation des conversations (défaut 30 ; purge automatique) |
| `APP_ASSISTANT_MAX_*` | plafonds : appels d'outils par message (12), tours par conversation (60), jetons par conversation (400 000) et par jour et par tenant (3 000 000) |

**Données et sous-traitance (RGPD).** Le fournisseur de modèle est un sous-traitant : à déclarer. En mode *conception*, l'assistant n'a accès
à **aucune donnée de dossier** (le catalogue d'outils est celui de `McpToolModes` en conception) : partent chez le fournisseur le texte saisi par l'administrateur,
les descriptions d'outils et les résultats d'outils de configuration (types, formulaires, processus, tables de décision, noms de connecteurs — jamais un secret).
N'y saisissez pas de données personnelles. L'assistant **ne publie jamais** (les processus et tables DMN restent des brouillons à relire), n'applique pas de bundle de
configuration et n'écrit jamais de secret de connecteur. Les conversations sont propres à leur auteur ; un administrateur ne lit pas celles d'un autre.
Le pare-feu sortant doit autoriser le seul hôte de `APP_ASSISTANT_BASE_URL`.
Techniquement, l'assistant s'appuie sur le starter Spring AI Anthropic ; son auto-configuration est coupée (`spring.ai.model.chat=none`) et le modèle n'est construit que si `APP_ASSISTANT_ENABLED=true`. Les redirections HTTP ne sont jamais suivies et aucun appel n'est relancé automatiquement.

## 16. E-mail entrant et bus Azure (TODO §87)

Trois connecteurs interrogent un système externe à intervalle régulier (`imap-inbound`, `graph-mail-inbound`, `azure-service-bus`). Ils sont **inactifs tant qu'aucune instance n'est créée** et
activée dans *Admin → Connecteurs*.

| Variable | Rôle (défaut) |
|---|---|
| `APP_INBOUND_MAX_MESSAGES_PER_POLL` | messages traités par interrogation d'une instance (20) |
| `APP_INBOUND_MAX_MESSAGE_BYTES` | taille maximale d'un e-mail, au-delà : rangé sans analyse (26 214 400) |
| `APP_INBOUND_MAX_BODY_CHARS` | texte conservé du corps d'un e-mail (20 000) |
| `APP_INBOUND_MAX_ATTACHMENT_BYTES` | taille maximale d'une pièce jointe (10 485 760) |
| `APP_INBOUND_MIN_POLL_SECONDS` | intervalle minimal d'une instance (30) |
| `APP_INBOUND_MAX_BUS_MESSAGE_BYTES` | taille maximale d'un message de bus lu (1 048 576) |

**Réseau.** Le pare-feu sortant doit autoriser, pour chaque instance : l'hôte IMAP (993, ou 143 en STARTTLS), ou `*.servicebus.windows.net` (443), et — en OAuth2 —
le point d'accès des jetons (`login.microsoftonline.com`). Les hôtes doivent résoudre vers des adresses publiques.
**Microsoft Graph** (`graph-mail-inbound`) : sortie 443 vers `graph.microsoft.com` (ou `graph.microsoft.us`, `dod-graph.microsoft.us`, `microsoftgraph.chinacloudapi.cn`) et `login.microsoftonline.com`. Inscrire une application Entra ID avec la permission d'**application** `Mail.ReadWrite` (consentement administrateur), puis **la restreindre à la seule boîte voulue** par une stratégie d'accès d'application Exchange Online (`New-ApplicationAccessPolicy`) : sans elle, la permission donne accès à TOUTES les boîtes du tenant. La stratégie d'accès d'application est la voie historique ; Microsoft promeut désormais *RBAC for Applications* pour le même besoin — l'essentiel est que l'application ne voie qu'une boîte. Pas de mot de passe : seul `client_credentials` est accepté, avec `oauthScope = https://graph.microsoft.com/.default`.
**Données.** Un e-mail entrant peut contenir des données personnelles : il devient un dossier soumis aux règles de rétention habituelles ; les messages
traités restent dans la boîte (dossier `Myrmacta-processed`) et sont à purger selon votre politique. **Plusieurs répliques** : le créneau d'interrogation est pris
par comparaison-échange (D5), une seule réplique lit une boîte ou une file à la fois.

**PDF numérisés par SFTP (TODO §113, `sftp-pdf-inbound`).** Interrogé comme les connecteurs ci-dessus (`pollSeconds`, mêmes
limites `APP_INBOUND_*` : taille d'un PDF, nombre par interrogation). Sortie 22 (ou le port configuré) vers le serveur SFTP du
partenaire ; l'empreinte de la clé hôte est obligatoire. Les PDF traités sont déplacés dans `processedDirectory`, les refusés
dans `rejectedDirectory`, y compris un PDF écarté par l'antivirus, qui ne crée pas de courrier : la purge de ces dossiers
reste à la charge du partenaire ou de l'exploitant.

**Échéances de dossier (TODO §115).** Le job `DeadlineAlertJob` passe toutes les 15 minutes (`APP_DEADLINES_SCAN_INTERVAL_MS`,
défaut 900 000 ; premier passage après `APP_DEADLINES_INITIAL_DELAY_MS`, défaut 120 000). Il ne fait rien tant qu'aucun type
de dossier n'a de réglage d'échéance. Plusieurs répliques : chaque palier (rappel, escalade) est pris une seule fois en base.

## 17. Langue de l'interface (TODO §90)

L'interface existe en français et en anglais. Chaque utilisateur choisit sa langue (sélecteur en haut de page ; le choix reste dans son navigateur). Tant qu'il n'a rien choisi, la langue vient de
**`APP_I18N_DEFAULT_LOCALE`** (`fr` par défaut, ou `en`) puis du navigateur. Cette même valeur fixe la langue des **e-mails envoyés à des tiers sans profil** (invitation de tâche externe, invitation de signature) :
en anglais, le lien du portail porte `?lang=en`. Toute autre valeur arrête le démarrage. Les libellés saisis par le tenant (types, champs, statuts) restent dans la langue où ils ont été saisis.

## 19. Fournisseurs d'identité belges (FAS, itsme) — TODO §104

Deux usages, deux enregistrements chez chaque fournisseur, par tenant :

| Usage | Client | URI de retour à enregistrer chez le fournisseur |
|---|---|---|
| Agents (connexion à Myrmacta) | Keycloak, realm `myrmacta-<tenant>` | `https://<keycloak>/realms/myrmacta-<tenant>/broker/<fas\|itsme>/endpoint` |
| Tiers du portail (tâche à authentification forte) | l'instance Myrmacta elle-même, sans Keycloak | `<APP_PORTAL_PUBLIC_BASE_URL>/api/portal/identity/callback` |

**Conditions d'accès.** FAS (BOSA) couvre eID, itsme, eIDAS et le code à usage unique par une seule connexion OIDC ; il
est réservé aux administrations (communes, CPAS), qui signent la convention d'utilisation : c'est la commune, ou
l'intégrateur pour son compte, qui l'active. itsme en direct demande un contrat avec Belgian Mobile ID ou un courtier, et
impose `private_key_jwt`. L'usage du numéro de registre national suppose une **autorisation du Registre national**,
propre à la commune : Myrmacta ne l'écrit que dans un champ sensible désigné par le workflow.

### Realm par tenant (agents)

```bash
TENANT_DB_PASSWORD='…' KEYCLOAK_URL=https://auth.example.be PUBLIC_BASE_URL=https://myrmacta.example.be \
  scripts/provision-tenant.sh tenant_b --apply --instance-dir /etc/myrmacta/tenants --port 8082 \
  --realm-per-tenant --idp fas --idp itsme --password-login both
```

- `--realm-per-tenant` écrit `tenant_b.realm.json` (realm `myrmacta-tenant_b` : client BFF, rôles, profil, fournisseurs,
  flux) et prépare `tenant_b.keycloak.sh` ; `tenant_b.env` pointe `OIDC_ISSUER_URI` vers ce realm. Requiert `jq`. Sans
  l'option, rien ne change (realm partagé).
- `--password-login idp-only` : seuls FAS et itsme donnent accès à Myrmacta ; les comptes de rôle `secours` (créés par le
  script, avec `TENANT_ADMIN`, mot de passe temporaire et OTP) gardent le mot de passe pour administrer Myrmacta si FAS
  est indisponible. En `both` (défaut), le mot de passe Keycloak reste proposé à tous.
- `tenant_b.keycloak.sh`, idempotent, après `kcadm.sh config credentials …` :

  | Variable | Rôle |
  |---|---|
  | `FAS_DISCOVERY_URL`, `FAS_CLIENT_ID` | URL `.well-known/openid-configuration` de l'intégration ou de la production BOSA, identifiant du client |
  | `FAS_CLIENT_SECRET` | Facultatif : si BOSA a émis un secret ; sinon `private_key_jwt` avec la clé du realm (JWKS : `/realms/myrmacta-<tenant>/protocol/openid-connect/certs`) |
  | `ITSME_DISCOVERY_URL`, `ITSME_CLIENT_ID` | Idem pour itsme (toujours `private_key_jwt`) |
  | `SECOURS_PASSWORD` | En `idp-only` : mot de passe temporaire du compte de secours (`SECOURS_USERNAME`, défaut `secours`) |

  Un realm déjà présent est complété par import partiel : les flux d'authentification ne sont posés qu'à la création.
- Noms des claims (prénom, nom, e-mail) : `FAS_CLAIM_*` et `ITSME_CLAIM_*` au provisionnement, à confirmer auprès du
  fournisseur. Aucun mapper ne pose le NRN ni le `tenant_id` sur le compte d'un agent.
- **Migration d'un tenant du realm partagé** : provisionner son realm, recréer ou exporter-importer ses comptes avec leur
  `tenant_id` (le `sub` change : refaire les droits par type et les assignations), puis changer `OIDC_ISSUER_URI`. Pas
  d'outil de migration automatique.

### Authentification forte des tiers (portail)

Désactivée par défaut ; elle suppose le portail (§9). Activée, le démarrage est refusé sans fournisseur complet ni clé.

| Variable | Rôle |
|---|---|
| `APP_PORTAL_STRONG_AUTH_ENABLED` | `true` pour l'activer (un BPMN avec `flowable:portalIdentityField` est refusé sinon) |
| `APP_PORTAL_STRONG_AUTH_SIGNING_KEY_FILE`, `…_SIGNING_KEY_ID` | Clé RSA ≥ 2048 de l'instance, PEM PKCS#8 (`openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out portal.pem`) ; publiée en JWKS sur `<APP_PORTAL_PUBLIC_BASE_URL>/api/portal/identity/jwks`, URL à donner au fournisseur |
| `APP_PORTAL_STRONG_AUTH_PREVIOUS_SIGNING_KEY_FILE` | Clé précédente, encore publiée pendant une rotation |
| `APP_PORTAL_STRONG_AUTH_ENCRYPTION_KEY_FILE` | Clé de déchiffrement d'un ID token chiffré (itsme) |
| `APP_PORTAL_STRONG_AUTH_IDENTITY_TTL` | Validité d'une identité vérifiée (défaut `60m`, plafond `4h`) |
| `APP_PORTAL_STRONG_AUTH_PROVIDERS_FAS_ISSUER_URI`, `…_CLIENT_ID`, `…_CLIENT_SECRET` (facultatif), `…_SCOPES`, `…_ACR_VALUES` | Client du portail chez FAS (même forme pour `…_PROVIDERS_ITSME_…`) |
| `…_PROVIDERS_FAS_CLAIMS_NRN`, `…_CLAIMS_GIVEN_NAME`, `…_CLAIMS_FAMILY_NAME`, `…_CLAIMS_LEVEL` | Noms des claims dans l'ID token |
| `…_PROVIDERS_FAS_LEVELS_HIGH`, `…_LEVELS_SUBSTANTIAL` | Valeurs du claim de niveau (listes) ; toute autre valeur vaut « faible », donc un refus |

Les noms de claims et de niveaux de FAS et d'itsme n'ont pas de valeur par défaut : ils ne sont confirmés par aucune
source publique et seront vérifiés lors de la recette réelle (issue [#18](https://github.com/superjojo79/Myrmacta/issues/18)). Le NRN et le vérificateur PKCE sont chiffrés
avec `APP_CONNECTOR_MASTER_KEY`. Désactiver l'authentification forte laisse les tâches qui l'exigent sans moyen de
réponse : les terminer ou les réassigner avant.

### Dev local et recette

- `docker compose up` importe un **simulateur FAS** (realm `fas-simulateur`, utilisateurs `alice`, `bruno`, `faible`,
  `erika`, `agent.dupont`, mot de passe = identifiant), branché sur le realm de dev `myrmacta` (bouton « eID, itsme et
  autres (FAS simulé) »). Son client `portail-dev` attend la JWKS de l'instance de dev (`MYRMACTA_PORTAL_JWKS_URL`).
- `scripts/keycloak-realm-smoke.sh` rejoue la recette sur un vrai Keycloak 26.7.1 (distribution zip et Java 21, ou
  `KEYCLOAK_HOME`) : realm généré appliqué deux fois, connexion par le simulateur, compte sans `tenant_id`, aucun NRN
  dans l'ID token, rattachement d'un compte existant, mot de passe direct en `both`, refus en `idp-only`, compte de
  secours avec OTP, client M2M de chaque tenant (§21).


## 20. Pré-vérification IA des dossiers (TODO §106)

La brique « Pré-vérification IA » et le panneau de la fiche sont **désactivés par défaut** : sans configuration, aucune
requête ne sort de l'instance, un BPMN qui contient la brique est refusé au déploiement et l'API comme les outils MCP
n'existent pas ([spec 48](../specs/48-preverification-ia.md)). Configuration distincte de l'assistant de conception (§15).

| Variable | Rôle |
|---|---|
| `APP_PRECHECK_ENABLED` | `true` pour l'activer (démarrage refusé si la configuration est incohérente) |
| `APP_PRECHECK_PROVIDER` | `openai-compatible` (défaut) ou `anthropic` |
| `APP_PRECHECK_BASE_URL` | point d'accès, par exemple `https://api.mistral.ai/v1`, `http://localhost:11434/v1` (Ollama), un vLLM interne ou le point d'accès compatible OpenAI d'une ressource Azure OpenAI ; **https obligatoire** hors boucle locale |
| `APP_PRECHECK_API_KEY` | clé du fournisseur — **secret serveur** ; facultative pour un serveur local |
| `APP_PRECHECK_MODEL` | modèle, par exemple `mistral-small-latest` ; il doit accepter une réponse au format JSON contraint (`json_schema`) |
| `APP_PRECHECK_REASONING_EFFORT` | vide par défaut (rien n'est envoyé) ; `none`, `minimal`, `low`, `medium`, `high` ou `xhigh`, transmis tel quel en `reasoning_effort` (`openai-compatible` seulement). Un modèle qui raisonne avant de répondre (Qwen 3, gpt-oss sous Ollama ou vLLM) peut consommer tout `APP_PRECHECK_MAX_OUTPUT_TOKENS` en réflexion : la réponse est coupée, l'exécution échoue et le journal le signale. `none` coupe la réflexion |
| `APP_PRECHECK_ALLOW_PLAIN_HTTP` | `true` pour un serveur interne en HTTP : **les données du dossier circulent alors en clair** sur le réseau ; à réserver à un segment isolé |
| `APP_PRECHECK_TIMEOUT_SECONDS` | délai d'un appel (120) |
| `APP_PRECHECK_MAX_TOKENS_PER_DAY` | plafond de jetons par jour UTC et par instance (1 000 000) ; atteint, la brique tombe en incident rejouable |
| `APP_PRECHECK_MAX_OUTPUT_TOKENS`, `…_MAX_PIECES_READ`, `…_MAX_PAGES_PER_PIECE`, `…_MAX_CHARS_PER_PIECE`, `…_MAX_CHARS_TOTAL`, `…_MAX_QUESTIONS` | bornes d'un appel (2 000 jetons de sortie ; 10 pièces, 30 pages, 30 000 caractères par pièce, 100 000 au total ; 20 questions) |
| `APP_PRECHECK_QUEUE_POLL_DELAY` | intervalle du relais des relances (5 s) |
| `APP_PRECHECK_MAX_RERUNS_PER_DOSSIER_PER_DAY` | relances (bouton, MCP) par dossier sur 24 h (5) ; au-delà de 80 % du plafond du jour, les relances sont refusées pour garder le reste aux workflows |

**Choisir le fournisseur.** Les champs et pièces désignés par la brique partent chez lui : préférez un fournisseur
hébergé dans l'UE (Mistral, Azure OpenAI en région UE) ou un modèle auto-hébergé (vLLM, Ollama) sur le réseau de
l'instance. Le pare-feu sortant doit autoriser le seul hôte de `APP_PRECHECK_BASE_URL`. Les redirections ne sont
jamais suivies et aucun appel n'est relancé par le client HTTP ; le délai couvre la réponse entière ; une panne devient
un incident rejouable (Flowable retente le job 3 fois, chaque tentative est comptée dans le plafond) et sa cause est
journalisée (type d'erreur, statut HTTP). Une pièce dont la lecture dépasse 20 s est déclarée « trop complexe » : les
pièces déposées par des tiers (portail) sont analysées côté serveur ; activer le scan antivirus (§8) reste conseillé.

**Traces.** Relances, décisions sur les constats et exports du journal émettent `event=precheck_rerun_requested`,
`event=precheck_finding_decided` (décision précédente comprise) et `event=precheck_log_exported` dans le journal de
sécurité, avec des identifiants seulement.

**RGPD.** Le fournisseur est un **sous-traitant** (art. 28) : contrat et registre des traitements à jour. Seuls partent
les champs listés dans `precheckFields` et le texte des pièces marquées `lire` ; jamais un champ ni un type de pièce
sensible (refusé au déploiement, rattrapé à l'exécution). Le journal garde une empreinte SHA-256 de l'entrée, jamais
l'entrée elle-même. Une **analyse d'impact (AIPD)** est recommandée avant la mise en service. Aucune décision n'est
automatisée (art. 22) : l'agent accepte ou écarte chaque constat, et un routage ne s'appuie que sur les contrôles
déterministes.

**AI Act.** Tâche préparatoire sous supervision humaine : les constats du modèle sont marqués « IA » sur la fiche,
sourcés et journalisés (modèle, version du prompt, décisions). Pour un usage qui touche à l'**éligibilité à une aide ou
à un subside** (annexe III, 5 a), analysez la classification au cas par cas avant de l'activer.

**Évaluer un modèle avant la mise en service.** Le jeu d'évaluation de l'exemple riverain se rejoue contre le modèle
choisi (coûte des jetons ; hors CI) :

```bash
MYRMACTA_EVAL_BASE_URL=https://api.mistral.ai/v1 MYRMACTA_EVAL_API_KEY=… MYRMACTA_EVAL_MODEL=mistral-small-latest \
  ./mvnw test -Dtest=PrecheckEvaluation -Dsurefire.failIfNoSpecifiedTests=false -Dskip.frontend=true
```

Le rapport `target/precheck-evaluation.md` donne la précision et le rappel par type de constat.

## 21. Recette sur environnement réel (TODO §125)

À jouer avant le premier client, puis après toute modification de l'adaptateur ClamAV, de
`scripts/provision-tenant.sh` ou de la version de Keycloak. Les deux recettes sont hors `./mvnw verify`.

**ClamAV.** `ClamAvAttachmentScanIT` démarre un vrai `clamd` (`clamav/clamav:1.4`, Testcontainers) : un fichier
EICAR est refusé, un fichier sain accepté, et l'arrêt de `clamd` en cours de route laisse passer le fichier en
incrémentant le compteur de fail-open. Docker ou Podman requis (Windows : `podman machine start`, rien d'autre à
configurer). Le premier démarrage charge les signatures et prend quelques minutes. Sans `-Dclamav.it=true`, le
test est ignoré, y compris dans `./mvnw verify` ; avec, un démon absent le fait échouer.

```bash
./mvnw test -Dtest=ClamAvAttachmentScanIT -Dclamav.it=true -Dskip.frontend=true
```

**Keycloak.** `scripts/keycloak-realm-smoke.sh` (Java 21+, `jq`, `python3`, `curl`, `unzip`) rejoue la recette du
§19 (« Dev local et recette »), puis vérifie le client machine-to-machine de chaque tenant : token
`client_credentials`, claims `tenant_id`, `roles` (`API_SERVICE`) et `azp` (égal à `M2M_TRUSTED_CLIENT_IDS` du
`<tenant>.env` généré), mappers inchangés après deux applications, refus du secret d'un
autre tenant. Une ligne `ok` ou `ÉCHEC` par vérification ; `SMOKE_KEEP=1` garde les journaux.

```bash
bash scripts/keycloak-realm-smoke.sh
```

**En CI.** Le workflow « Recette sur environnement réel » (`.github/workflows/recette-env-reel.yml`) joue les deux
recettes sur `ubuntu-latest` ; il ne se lance qu'à la main (onglet Actions, « Run workflow »).

**Hors de cette recette.** Les connexions par FAS et itsme réels attendent un contrat (intégration BOSA,
environnement de test itsme) ; la liste des vérifications est suivie dans une issue rattachée au §104.
