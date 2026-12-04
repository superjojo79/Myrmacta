# Contrats REST de http-rest (JSON Schema, OpenAPI) — document de travail

Issue : #170 · Spec du domaine : [spec 06](../specs/06-connecteurs.md), [spec 18](../specs/18-connecteur-http-rest-service.md) ·
Points du registre : [§158](../decisions/158-contrats-de-requete-et-de-reponse-http-rest.md) (nouveau), [§78](../decisions/078-mapping-d-une-reponse-de-connecteur-champs.md),
[§112](../decisions/112-orchestration-technique-requete-construite-par-le-bpmn.md), [§157](../decisions/157-http-rest-authentification-basic-et-en-tetes-d-instance.md)

## Cadrage

### Problème et utilisateurs

Aujourd'hui, ce que `http-rest` envoie et reçoit n'est décrit nulle part. Les utilisateurs sont les concepteurs de
workflows (IT, consultants, assistant IA via MCP) et l'administrateur du tenant qui configure les instances.

Faits vérifiés dans le code et le guide (une première lecture était incomplète sur le point 2) :

1. **Requête.** `flowable:connectorRequest` est une expression JSONata (`ConnectorServiceTask`, `BusinessExpressionContext`)
   qui produit `{method, path, pathParams, query, headers, body}` ; validée au déploiement pour sa syntaxe seulement. Rien ne dit
   quelles opérations existent, quels paramètres sont obligatoires, ni quelle forme a le `body`. Un `body` objet part en JSON,
   mais `Content-Type` n'est jamais posé (`HttpRestConnector`, guide §4 : « ajouter `Content-Type` dans `headers` »).
2. **Réponse.** Le connecteur renvoie `{status, body}` (`body` texte, borné à `maxResponseBytes`, 5 Mio par défaut). Le moteur
   d'expressions ajoute **`connectorResult.json`** (corps lu comme JSON, ≤ 256 Ko, ≤ 24 niveaux, grands nombres en texte exact) et la
   brique **`fieldMappingTask`** (§78) écrit des expressions JSONata dans des champs **déclarés** du dossier, avec la validation de type
   habituelle, tout ou rien. Ce mapping existe donc ; il manque seulement le contrat qui le guide.
3. **Ce qui manque réellement.**
   - aucune description d'opération (catalogue), donc aucun choix guidé dans l'éditeur ni via MCP ;
   - aucune validation de la requête avant l'envoi (un champ obligatoire absent n'échoue qu'au retour `400` du service) ;
   - aucun contrôle de la forme de la réponse : `connectorResult.json.scroe` est détecté à l'exécution seulement (« expression sans valeur »,
     échec nommant le champ) ;
   - le type d'une valeur reçue n'est contrôlé que **à l'écriture dans le champ** (§78), pas par rapport à ce que le service promet ;
   - aucune aide à la conception : ni squelette de `connectorRequest`, ni squelette de `fieldMapping`.
4. **Webhook entrant** : `config.mapping` (`SimpleJsonPathMapper`, chemins pointés seulement) ; aucune validation du payload par schéma. Hors
   périmètre des premiers lots (voir lot 5).

### Besoins

- **B1** Décrire une fois, par instance, les opérations d'un service : méthode, chemin, paramètres, corps, réponses par statut.
- **B2** Source du contrat au choix : saisie en **JSON Schema** (figer un contrat) ou **import d'un document OpenAPI** (exploiter un service existant).
- **B3** Le concepteur choisit une opération par son identifiant au lieu d'écrire méthode et chemin.
- **B4** Requête validée **avant** envoi, réponse validée **après** réception, selon une politique réglable.
- **B5** Génération d'assistance : squelette de `connectorRequest` (entrées) et de `fieldMapping` (sorties, avec compatibilité de type
  vers `FieldType`), proposé à la conception, **jamais appliqué en silence au runtime**.
- **B6** Avertir au déploiement quand un chemin `connectorResult.json.x` d'un mapping n'existe pas dans le schéma de réponse.
- **B7** Rétrocompatibilité totale : un processus ou une instance sans contrat se comporte exactement comme aujourd'hui.

### Périmètre / hors-périmètre

- Dans : modèle de contrat par instance, stockage, API d'admin, import OpenAPI 3.0/3.1 JSON et YAML (sous-ensemble), exécution par
  opération, validation, outils MCP en lecture, aide à la conception.
- Hors : SOAP, GraphQL, `multipart` et corps binaires (JSON et texte seulement), flux d'autorisation OpenAPI (`securitySchemes` ignoré :
  l'authentification reste `authMode`), génération de code client, `$ref` distant, webhooks OpenAPI 3.1 (`webhooks:`), callbacks, retries
  (§48 hors périmètre), changement du format `{status, body}`, remplacement de JSONPath du webhook entrant par JSONata (issue séparée).

### Critères de succès (vérifiables)

1. Une instance peut porter un contrat ; sans contrat, la suite de tests existante passe sans modification (B7).
2. Un BPMN avec `flowable:connectorOperation="x"` est refusé au déploiement si `x` est absent du contrat (message nommant l'opération).
3. Une requête qui viole le schéma n'est **pas envoyée** (échec de l'activité, message sans valeur de champ) ; test sur un faux serveur
   qui prouve qu'aucun appel n'est parti.
4. Une réponse conforme alimente `connectorResult` comme avant ; une réponse non conforme est signalée selon la politique choisie.
5. Un document OpenAPI hostile (`$ref` distant, alias YAML en cascade, schéma énorme ou récursif, `pattern` pathologique, `servers` vers
   une adresse interne) est refusé ou neutralisé, chaque cas avec un test ; la cible des appels reste `baseUrl`.
6. Un import OpenAPI valide produit un contrat équivalent à sa saisie manuelle en JSON Schema.
7. Aucun secret ni valeur du dossier dans les messages d'erreur, le journal ou le contrat stocké.

### Contraintes

Java 25, Spring Boot 4, JPA seulement (§122, entité `*JpaEntity`, dépôt Spring Data), nouveau changeSet Liquibase par schéma de tenant,
jamais de changeSet modifié, architecture hexagonale (parseurs et validateurs en infrastructure ou domaine pur selon la dépendance),
`OutboundUrlGuard` et `PinnedHttpClient` pour tout accès réseau, accès `TENANT_ADMIN` + CSRF comme les instances, promotion de configuration
(spec 35 : les instances de connecteur y figurent, à étendre au contrat, voir Q7), exposition MCP en lecture, documentation à mettre à jour
(spec 06 et 18, guide de conception §3septies et §4, guide utilisateur, §158).

Validé par l'utilisateur le : Q1, Q3 et Q4 tranchées le 2026-12-04 ; hypothèses Q2, Q5 à Q9 confirmées le 2026-12-04.

## Options et arbitrages

| Option | Principe | Avis |
|---|---|---|
| **O1** Schéma dans le BPMN | `flowable:requestSchema` et `responseSchema` sur chaque tâche | Écarté : duplication par tâche, XML illisible, aucun partage entre processus, pas de catalogue pour MCP. |
| **O2** Contrat natif JSON Schema par instance | Catalogue d'opérations saisi à la main | Couvre « figer un contrat » seulement. |
| **O3** Catalogue d'opérations par instance, deux sources | Modèle unique en JSON Schema ; saisi à la main **ou** produit par import OpenAPI | **Recommandé.** Un seul chemin d'exécution, OpenAPI n'est qu'une source qu'on fige à l'import. |
| **O4** OpenAPI à l'exécution | Garder le document brut, le relire et résoudre `$ref` à chaque appel | Écarté : dérive entre le document et le service, résolution de `$ref` distants (SSRF), coût de parsing à chaque appel, surface d'attaque permanente. |

**Pourquoi O3.** L'import transforme le document en catalogue normalisé au moment de l'enregistrement, où l'on peut tout borner et
rejeter. L'exécution ne lit que le catalogue, qui est du JSON Schema déjà validé. Le même mécanisme sert les deux demandes de Benoit.
Les `servers` du document sont **ignorés** : la cible reste `baseUrl` (§112), sinon un document hostile redirigerait les appels et les
identifiants d'instance.

### Modèle (proposition)

`ConnectorContract` rattaché à une instance, révisions immuables numérotées, une seule active. Une opération :
`operationId` (identifiant stable `[A-Za-z][A-Za-z0-9_]*`, ≤ 64), `method`, `pathTemplate` (mêmes règles que `path` de §112),
`pathParams` / `query` / `headers` (JSON Schema de propriétés, `required`), `requestBody` (`contentType`, `schema`), `responses`
(statut ou `default` → `contentType`, `schema`), `summary` (≤ 200). Sous-ensemble JSON Schema accepté : `type`, `properties`, `required`,
`items`, `enum`, `const`, `format` (`date`, `date-time`, `uuid`, `email`), bornes numériques et de longueur, `pattern` plafonné, `oneOf`/`anyOf`,
`$ref` **local** vers le même contrat, `nullable`/`type: [x, "null"]`. Le reste (`$dynamicRef`, `$ref` distant, `not`, `if/then/else`) est refusé
à l'enregistrement avec un message précis.

### Exécution (proposition)

- Attribut littéral `flowable:connectorOperation="<operationId>"` sur « Appeler un connecteur », exigeant `connectorInstanceId` littéral
  (comme `connectorRequest`). `connectorRequest` ne produit alors **que les arguments** `{pathParams, query, headers, body}` ; la méthode et le
  chemin viennent du contrat. Gain de sécurité : le processus ne choisit plus un chemin libre sur l'hôte, il choisit une opération déclarée.
  `method` ou `path` fournis avec une opération sont refusés.
- `Content-Type` posé depuis le contrat quand l'opération a un corps JSON (en mode opération seulement, pour ne rien changer ailleurs).
- Validation de la requête avant envoi (`pathParams`, `query`, `headers` posés par l'appelant, `body`) ; échec de l'activité, message =
  chemin JSON + règle, jamais la valeur.
- Réponse : `connectorResult` garde `{status, body}` et `json` ; on ajoute **une clé facultative** `contract` (`{operation, valid, violations[≤ 20]}`)
  seulement en mode opération. Les statuts d'erreur HTTP ne font toujours pas échouer l'activité.
- Politique `contractMode` par instance : `OFF`, `WARN`, `ENFORCE`, avec défaut **`ENFORCE` pour la requête et `WARN` pour la réponse**
  (voir Q3).
- Aide à la conception : outils MCP `list_connector_operations` et `describe_connector_operation` (lecture), éditeur : sélecteur d'opération,
  squelette `connectorRequest` et `fieldMapping` (JSON Schema → `FieldType` : `string`→STRING, `number|integer`→NUMBER, `boolean`→BOOLEAN,
  `format: date`→DATE, objet `{amount,currency}`→MONEY, tableau d'objets→REPEATABLE_GROUP, inconnu → à choisir). Au déploiement, un chemin
  `connectorResult.json.a.b` absent du schéma de réponse produit un **avertissement** (JSONata est dynamique : jamais une erreur).

## Sécurité

| Risque | Mesure |
|---|---|
| **SSRF au chargement d'un OpenAPI par URL** | Pas d'URL au lot 3 : dépôt de fichier ou texte collé. L'URL (lot 5) passe par `OutboundUrlGuard` + `PinnedHttpClient` (IP figée, https public, pas de redirection, délai, plafond de taille, `Content-Type` JSON/YAML), uniquement vers l'hôte de `baseUrl` ou une liste d'hôtes autorisée par l'admin. |
| **SSRF par `$ref` distant et `servers`** | `$ref` distant refusé ; `servers` lus pour information puis jetés ; la cible reste `baseUrl`. |
| **Bombes YAML / JSON** | YAML 1.2 sans types personnalisés, alias limités (`maxAliasesForCollections`), taille ≤ 2 Mio, profondeur ≤ 32, ≤ 500 opérations, ≤ 5 000 schémas, `$ref` cycliques détectés. |
| **ReDoS (`pattern`)** | `pattern` ≤ 256 caractères, motif évalué par un moteur à délai (ou refus des quantificateurs imbriqués), validation exécutée avec un plafond de temps et de nœuds (comme le moteur d'expressions). Voir Q5. |
| **Secrets** | `securitySchemes`, `examples`, `default` de paramètres d'en-tête `Authorization` jetés à l'import. Le contrat n'est pas un secret mais n'en contient jamais ; les identifiants restent dans `authMode` / `customHeaders` chiffrés (§157). Document brut non conservé, non journalisé. |
| **Fuite de données du dossier** | Messages de violation = chemin + règle, jamais la valeur ; les champs sensibles restent illisibles pour `connectorRequest` (inchangé). |
| **Injection via descriptions (MCP, IA)** | `summary` et `description` sont des données non fiables : plafonnées, texte brut, exposées comme telles par MCP ; pas de description complète dans le contexte de l'assistant. |
| **Contournement de `baseUrl`** | Les règles de chemin de §112 s'appliquent au `pathTemplate` à l'enregistrement **et** à l'exécution (revalidation). |
| **Autorisation** | `TENANT_ADMIN` + CSRF pour écrire ; MCP en lecture pour `WORKFLOW_ADMIN` et `TENANT_ADMIN` ; événement d'audit à chaque révision (qui, instance, empreinte, nombre d'opérations). |
| **Dépendance d'exécution** | Voir Q4 : un validateur JSON Schema et un lecteur OpenAPI tiers élargissent la surface ; `swagger-parser` est écarté a priori (lourd, résolution de `$ref` distants par défaut). |

## Compatibilité et impact sur l'existant

- **Aucune rupture.** `connectorOperation`, `connectorContract` et `contract` sont additifs. Sans eux, `ConnectorServiceTask`, `HttpRestConnector`,
  `connectorResult = {status, body}`, `fieldMappingTask` et l'exemple `onboarding-collaborateur` ne changent pas.
- **BPMN déjà déployés** : aucun effet ; leurs `connectorRequest` restent valides (méthode et chemin libres sous `baseUrl`).
- **Mélange** : une instance avec contrat accepte les deux styles ; le style « opération » est opt-in par tâche. Une option d'instance
  « opérations seulement » (refuser tout `connectorRequest` libre) est utile pour verrouiller (D-ORCH-BUILT-REQUEST-ONLY étendu), proposée mais non défaut.
- **Évolution d'un contrat** : révision immuable ; le BPMN ne référence que l'`operationId`. Retirer une opération utilisée est refusé tant
  qu'une définition déployée la référence (contrôle à l'enregistrement, par recherche dans les définitions actives).
- **Catalogue des briques** : nouvelle version, nouvel attribut dans `BlockAttributeRules` et dans le validateur de déploiement
  (`FlowableBpmnParserAdapter`) ; `list_bpmn_building_blocks` le porte.
- **Données** : un changeSet nouveau (tables de contrat, schéma de tenant), aucune transformation de données existantes.
- **Promotion de configuration** (spec 35) : le contrat voyage avec l'instance (à vérifier : format de `connectors/`, tranche).
- **Documentation** : specs 06 et 18, guide de conception, guide utilisateur, registre §158 (statut puis clôture), `identifiants.md`.

## Questions ouvertes

| Question | Options | Recommandation | Statut |
|---|---|---|---|
| **Q1** Modèle | O2 seul, O3, O4 | O3, livré en deux temps (manuel d'abord, OpenAPI ensuite) | tranchée par Benoit le 2026-12-04 : O3 |
| **Q2** Où vit le contrat | par instance (une instance = un service) ; bibliothèque de contrats partagés entre instances | par instance au départ : une instance a un seul `baseUrl`, donc un seul service ; une bibliothèque se déduira plus tard | tranchée par Benoit le 2026-12-04 (hypothèse confirmée) |
| **Q3** Politique de validation | `ENFORCE` partout ; `WARN` partout ; requête stricte et réponse en avertissement | requête `ENFORCE`, réponse `WARN` : les OpenAPI publiés sont souvent inexacts, mais une requête invalide ne doit jamais partir | tranchée par Benoit le 2026-12-04 : requête `ENFORCE`, réponse `WARN` |
| **Q4** Dépendances | validateur JSON Schema tiers (par ex. networknt, compatibilité Jackson 3 à vérifier) et lecteur OpenAPI maison ; ou validateur maison du sous-ensemble ; `swagger-parser` | validateur tiers éprouvé + lecteur OpenAPI maison limité au sous-ensemble ; décision de dépendance à prendre avant le lot 1 | tranchée par Benoit le 2026-12-04 : validateur tiers + lecteur maison (version et compatibilité Jackson 3 à vérifier au lot 1) |
| **Q5** `pattern` et ReDoS | refuser `pattern` ; le plafonner et le borner en temps | plafonner (≤ 256) avec délai d'exécution | tranchée par Benoit le 2026-12-04 (hypothèse confirmée) |
| **Q6** Import par URL | jamais ; lot 5 avec garde SSRF ; dès le lot 3 | lot 5, après usage réel du dépôt de fichier | ouverte |
| **Q7** Promotion entre environnements | contrat promu avec l'instance ; contrat saisi à chaque environnement | promu avec l'instance | tranchée par Benoit le 2026-12-04 (hypothèse confirmée) |
| **Q8** Lien mapping et contrat | avertissement au déploiement ; erreur ; rien | avertissement seulement | tranchée par Benoit le 2026-12-04 (hypothèse confirmée) |
| **Q9** Instance « opérations seulement » | défaut ; option ; absente | option, non défaut | tranchée par Benoit le 2026-12-04 (hypothèse confirmée) |

## Lots (proposition, chacun livrable seul en une PR)

| Lot | Contenu | Statut | PR |
|---|---|---|---|
| 0 | Cadrage : ce document, §158 (ouvert) | en cours | — |
| 1 | Modèle et stockage du contrat : domaine, validateur du sous-ensemble JSON Schema, changeSet + entités JPA, API d'admin (CRUD, révisions, audit), validation à l'enregistrement (bornes, `$ref` local seulement, `pathTemplate` §112). Dépendance : networknt 3.0.1, déjà transitif via Spring AI (Jackson 3, compatible) | livré (PR 168) | #168 |
| 2 | Exécution : `flowable:connectorOperation`, validation au déploiement, construction de la requête depuis le contrat, `Content-Type`, validation requête/réponse, `contractMode`, clé `contract` du résultat, catalogue des briques | à faire | — |
| 3 | Import OpenAPI (fichier ou texte, JSON/YAML, 3.0 et 3.1, `$ref` locaux, bornes, aperçu avant activation, rejet nommé de ce qui est ignoré) + écran d'admin | à faire | — |
| 4 | Aide à la conception : outils MCP de lecture, sélecteur d'opération dans l'éditeur, squelettes `connectorRequest` et `fieldMapping`, avertissement de chemins de réponse au déploiement, guides | à faire | — |
| 5 | Optionnel : import par URL (garde SSRF), resynchronisation avec comparaison de révisions, schéma de payload du webhook entrant | à faire | — |

Prochaine action : lot 2 (exécution par opération).

## Preuves

| Date | Commande | Résultat |
|---|---|---|
| 2026-12-04 | `scripts/check-docs.sh` | tous les contrôles ok |
| 2026-12-04 | `./mvnw test -Dtest=ContractRulesTest,JsonSchemaCompilerTest,ManageConnectorContractUseCaseImplTest,ConnectorContractApiTest,ArchitectureRulesTest,OpenApiContractIT` | 20 + 4 + 6 + 7 + 11 + 1 tests, 0 échec (JDK 21, `-Dmaven.compiler.release=21`) |

## Revue de clôture

Sans objet (cadrage).
