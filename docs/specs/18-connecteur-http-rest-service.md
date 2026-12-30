# Activation du connecteur `http-rest` en rôle SERVICE

> **Statut : première analyse fonctionnelle, aucune décision technique tranchée.** À affiner en
> phase `dev-lifecycle` (requirements → design) avant tout code — voir « Points ouverts » en fin de
> document. Choisi comme prochaine feature le 2026-08-31 : le backlog V1 (analyses 01–17 + tous les
> points du registre des décisions) est entièrement livré, [`FILE-ATTENTE.md`](https://github.com/superjojo79/FlowForge/blob/e91aa7b0f1d781e02e8418a72da40cf6b027d9ce/FILE-ATTENTE.md) était explicitement vide ; ce sujet a
> été retenu parmi trois pistes proposées à l'utilisateur (les deux autres — outillage provisioning,
> sweep tech-debt — restent en réserve, voir [`DEFERRED-FEATURES.md`](https://github.com/superjojo79/FlowForge/blob/e91aa7b0f1d781e02e8418a72da40cf6b027d9ce/DEFERRED-FEATURES.md) §1/§4).

---

## 1. Constat — l'écart actuel

[README.md](../../README.md) et [06-connecteurs.md](06-connecteurs.md) le documentent déjà en toutes
lettres : le catalogue V1 livré pour `http-rest` est **TRIGGER seulement** ; la capacité SERVICE est
un « skeleton non enregistré ».

Constat confirmé côté code :

- `HttpRestServiceConnector`
  (`src/main/java/be/myrmacta/infrastructure/connector/builtin/HttpRestServiceConnector.java`)
  existe et fonctionne déjà en isolation : il réutilise `OutboundUrlGuard` (hardening SSRF — pin IP,
  blocage réseaux privés/loopback/link-local, déjà livré pour les webhooks sortants de notification)
  pour un appel HTTP GET, et ne renvoie jamais `instance.config()` dans son résultat (contrat
  anti-fuite de secrets, D-SECRETS-AUDIT). 7 tests dédiés le couvrent
  (`HttpRestServiceConnectorTest.java`), y compris deux qui **verrouillent explicitement l'état
  actuel** : `connector_doesNotImplementConnectorDefinition` et `connector_isNotASpringBean`.
- Mais il **n'implémente pas `ConnectorDefinition`** et n'est annoté ni `@Component` : `Connector­Registry`
  ne le charge jamais. Aucun appel ne peut l'atteindre — `ExecuteConnectorUseCaseImpl.execute(...)`
  résout le type depuis `ConnectorCatalog.get(instance.connectorType())`, qui ne connaît que le bean
  `HttpRestTriggerConnector` (capability `TRIGGER`), et rejette explicitement toute demande SERVICE
  sur ce type avec `UnsupportedOperationException`.
- **Tout le reste de la chaîne de consommation SERVICE est déjà en production**, générique, et ne
  nécessite aucune évolution : `ConnectorServiceTask` (JavaDelegate Flowable,
  `@Component("connectorServiceTask")`,
  `src/main/java/be/myrmacta/infrastructure/flowable/ConnectorServiceTask.java`), le contrôleur
  BFF `ConnectorExecuteController` et le contrôleur M2M `M2mConnectorExecuteController`
  (`infrastructure/web/connector`) appellent tous le même port `ExecuteConnectorUseCase`, déjà
  exercé aujourd'hui par le connecteur `flowable-signal` (seul type actuellement `BOTH`). Le
  `serviceTask` `${connectorServiceTask}` est déjà documenté au catalogue §7 de
  [docs/guides/GUIDE-CONCEPTION-BPMN.md](../guides/GUIDE-CONCEPTION-BPMN.md), avec un exemple générique
  d'instanciation/appel (§4) qui ne mentionne aucun type en particulier.
- L'écran d'admin connecteurs est lui aussi générique : il construit son formulaire depuis
  `ConnectorDefinition.getConfigSchema()` (`ConfigField` déclaratif) — d'après
  [docs/guides/GUIDE-CONCEPTION-BPMN.md §4](../guides/GUIDE-CONCEPTION-BPMN.md) « Étape 1 », créer une instance d'un
  nouveau type ne demande *a priori* aucun changement d'écran.

Autrement dit, comme pour `schema-champs-dynamiques` (§17) : le gros du travail (hardening
SSRF, plomberie d'exécution, UI d'instanciation) est déjà livré. Ce qui manque est plus étroit
qu'il n'y paraît, mais touche une **contrainte de modélisation** qu'il faut clarifier avant de
coder — voir §3.

---

## 2. Périmètre proposé

### Inclus (à confirmer en requirements)

1. Le connecteur `http-rest` devient appelable en rôle SERVICE depuis un `serviceTask`
   (`${connectorServiceTask}`), l'API BFF (`ConnectorExecuteController`) et l'API M2M
   (`M2mConnectorExecuteController`) — les trois consommateurs génériques existants, sans
   modification de leur code.
2. Le hardening SSRF déjà livré (`OutboundUrlGuard`, pin IP D-44) s'applique à tout appel sortant
   `http-rest` SERVICE, sans exception ni contournement.
3. Mise à jour de la documentation qui affirme aujourd'hui explicitement « TRIGGER seulement » :
   tableau catalogue de [06-connecteurs.md](06-connecteurs.md), [README.md](../../README.md) (§ Système
   de connecteurs), et le point du registre des décisions ou de [`FILE-ATTENTE.md`](https://github.com/superjojo79/FlowForge/blob/e91aa7b0f1d781e02e8418a72da40cf6b027d9ce/FILE-ATTENTE.md) qui référence ce skeleton comme
   « hors V1 ».
4. Sort des deux tests qui verrouillent volontairement l'état « non activé »
   (`connector_doesNotImplementConnectorDefinition`, `connector_isNotASpringBean`) — à réécrire pour
   refléter le nouvel état, pas à supprimer sans remplacement (les autres tests du fichier couvrent
   le SSRF/anti-fuite et doivent survivre à l'activation).

### Explicitement hors périmètre (V1)

| Sujet | Pourquoi hors périmètre |
|---|---|
| Connecteurs `scheduler`, `smtp`, `s3-minio`, Kafka, import batch, ERP | Toujours hors V1 (README.md) — non concernés par cette feature, qui ne porte que sur `http-rest`. |
| Authentification sortante avancée (OAuth2 client credentials vers le service tiers appelé) | Le skeleton actuel ne porte aucune authentification sortante ; un simple en-tête statique (`Authorization` fixe en config `PASSWORD`) est le maximum raisonnable pour cette V1 — un flux OAuth2 complet côté connecteur serait un lot séparé. |
| Connecteur `http-rest` comme **cible** de retry/backoff applicatif dédié | Le comportement d'erreur du skeleton (`IllegalStateException` sur échec réseau) remonte tel quel à l'appelant (`ConnectorServiceTask`/contrôleurs) — pas de politique de retry spécifique à ce connecteur en V1, cohérent avec l'absence de retry générique aujourd'hui sur `ExecuteConnectorUseCase`. |
| Réponses non-JSON / autres formats de corps | Le skeleton actuel traite le corps de réponse comme une chaîne opaque (`response.body()`) ; aucun parsing structuré n'est proposé — resterait à la charge du BPMN consommateur (`connectorResult`) si besoin. |

---

## 3. Le point qui n'est pas prêt : une contrainte de modélisation, pas un trou technique

C'est la découverte la plus significative de cette analyse, et elle **conditionne le design** :
`ConnectorCatalog`/`ConnectorRegistry` indexent les définitions par `ConnectorDefinition.getType()`
dans une `Map<String, ConnectorDefinition>` — **un seul bean peut revendiquer le type `"http-rest"`.**

Aujourd'hui ce bean est `HttpRestTriggerConnector`
(`src/main/java/be/myrmacta/infrastructure/connector/builtin/HttpRestTriggerConnector.java`,
`@Component`), qui implémente `ConnectorDefinition` + `TriggerConnector` et déclare
`getCapability() = ConnectorCapability.TRIGGER`. `ExecuteConnectorUseCaseImpl` vérifie à la fois
`definition.getCapability().includesService()` **et** `definition instanceof ServiceConnector` avant
d'exécuter — les deux doivent être vrais sur le **même objet**.

Conséquence directe : le skeleton `HttpRestServiceConnector`, en tant que **classe séparée**, ne
peut structurellement pas être « juste enregistré » tel quel à côté de `HttpRestTriggerConnector` —
cela produirait deux beans `ConnectorDefinition` pour le même type, un conflit à l'initialisation du
registre. Il faut soit :

- **(a)** faire porter la capacité `ServiceConnector` par `HttpRestTriggerConnector` lui-même
  (implémente aussi `ServiceConnector`, capability devient `BOTH`, la logique du skeleton est
  fusionnée dedans — renommage de la classe envisageable, ex. `HttpRestConnector`) ;
- **(b)** introduire un mécanisme de capacité **par instance** plutôt que par type (un champ de
  config limitant une instance donnée à TRIGGER seul, SERVICE seul, ou les deux) — changement de
  modèle plus large que ce que documente aujourd'hui `ConnectorCapability` (propriété du *type*,
  pas de l'*instance*), à ne pas sous-estimer.

L'option (a) est la plus proche du skeleton existant et du modèle actuel (capability = propriété du
type, cohérent avec `flowable-signal` qui est déjà `BOTH` sur une seule classe). L'option (b) répond
à un besoin réel non couvert aujourd'hui — un admin qui veut un `http-rest` **TRIGGER seul** (webhook
entrant) sans exposer la capacité SERVICE sur cette même instance — mais n'a aucun précédent dans le
code actuel et élargirait significativement le scope. Voir D-CAPABILITY-SCOPE en points ouverts.

---

## 4. Modèle domaine — ce qui existe déjà et ce qui manque

```java
// domain/connector/model — déjà existant, inchangé quelle que soit l'option retenue
public interface ServiceConnector {
    Map<String, Object> execute(ConnectorInstanceData instance, Map<String, Object> inputParams);
}

public enum ConnectorCapability {
    TRIGGER, SERVICE, BOTH;
    public boolean includesService() { return this == SERVICE || this == BOTH; }
}
```

Ce qui **manque réellement** n'est pas le port domaine (déjà écrit, déjà exercé par
`flowable-signal`), mais la déclaration de configuration pour l'usage SERVICE. Le schéma actuel de
`HttpRestTriggerConnector.getConfigSchema()` ne porte que des champs **TRIGGER**
(`webhookAuthType`, `webhookSecret`, `processKey`, `dossierTypeCode`) — rien pour SERVICE. Le
skeleton, lui, ne lit **aucun** champ de config à l'exécution : l'URL vient entièrement de
`inputParams.get("url")` au moment de l'appel (variable `connectorInput` du `serviceTask`), et seule
la méthode `GET` est supportée, sans en-têtes ni corps :

```java
// infrastructure/connector/builtin/HttpRestServiceConnector.java — état actuel, isolé
public Map<String, Object> execute(ConnectorInstanceData instance, Map<String, Object> inputParams) {
    String urlString = (String) inputParams.get("url");             // dynamique par appel
    OutboundUrlGuard.PinnedEndpoint pinned = outboundUrlGuard.resolveSafe(urlString);
    HttpRequest request = HttpRequest.newBuilder(URI.create(pinned.requestUrl())).GET().build();
    // ... GET seul, pas de headers, pas de body
}
```

Si l'écran d'admin doit exposer des réglages SERVICE par instance (URL de base fixe, en-têtes par
défaut, authentification sortante — voir D-HTTP-CONFIG), `getConfigSchema()` doit grandir en
conséquence ; si au contraire tout reste piloté dynamiquement par `connectorInput` à chaque appel
(comme aujourd'hui), aucune évolution de schéma n'est nécessaire. C'est un point ouvert, pas une
évidence — voir §5.

---

## 5. Points ouverts

À trancher en phase requirements/design (`dev-lifecycle`), pas dans ce document :

1. **D-CAPABILITY-SCOPE** — option (a) capacité au niveau du *type* (`HttpRestTriggerConnector`
   devient `BOTH`, toute instance `http-rest` peut servir aux deux rôles) vs option (b) capacité au
   niveau de l'*instance* (nouveau champ de config limitant le rôle par instance) — voir §3. (a) est
   nettement plus proche du skeleton et du modèle existant (`flowable-signal`) ; (b) répond à un
   besoin produit réel mais élargit le scope et n'a aucun précédent dans le code.
2. **D-HTTP-METHODS** — GET seul (statu quo du skeleton) ou élargir à POST/PUT/DELETE avec corps
   JSON ? Un `serviceTask` qui *pousse* des données vers un système tiers (cas d'usage cité en
   exemple dans [06-connecteurs.md](06-connecteurs.md) pour un connecteur custom D365) est
   probablement le cas d'usage le plus attendu, mais n'est pas couvert par le skeleton actuel.
3. **D-HTTP-CONFIG** — le connecteur a-t-il besoin de champs de configuration par instance (URL de
   base, en-têtes par défaut, type d'authentification sortante — token statique en `PASSWORD`
   chiffré, sur le modèle de `webhookSecret`) ou reste-t-il entièrement piloté par `connectorInput`
   à chaque appel comme aujourd'hui ? Conditionne l'évolution de `getConfigSchema()`/`validate()`.
4. **D-HTTP-NAMING** — fusionner dans `HttpRestTriggerConnector` en le renommant (ex.
   `HttpRestConnector`, plus neutre si `BOTH`) ou garder le nom actuel et lui ajouter l'interface
   `ServiceConnector` ? Classe interne, aucune API publique concernée par le renommage.
5. **D-HTTP-TESTS** — sort de `HttpRestServiceConnectorTest.connector_doesNotImplementConnectorDefinition`
   et `.connector_isNotASpringBean`, qui vérifient explicitement l'état « non activé » : à réécrire
   en assertions positives (`ConnectorRegistry` résout bien `"http-rest"` en SERVICE) plutôt qu'à
   supprimer sans remplacement — le reste du fichier (SSRF, anti-fuite de secrets) doit continuer de
   protéger le code fusionné.
6. **Documentation à mettre à jour une fois livré** (rappel de convention, skill
   `myrmacta-conventions` § « Workflow de feature » point 6) : tableau catalogue de
   [06-connecteurs.md](06-connecteurs.md) (colonne « V1 livré »), [README.md](../../README.md) (§
   Système de connecteurs), et tout renvoi à ce skeleton comme « hors V1 » dans le registre des décisions (`docs/decisions/`) /
   [`DEFERRED-FEATURES.md`](https://github.com/superjojo79/FlowForge/blob/e91aa7b0f1d781e02e8418a72da40cf6b027d9ce/DEFERRED-FEATURES.md) / [`FILE-ATTENTE.md`](https://github.com/superjojo79/FlowForge/blob/e91aa7b0f1d781e02e8418a72da40cf6b027d9ce/FILE-ATTENTE.md).
7. **Nommage du lot** — aucun nom n'est encore réservé dans [`FILE-ATTENTE.md`](https://github.com/superjojo79/FlowForge/blob/e91aa7b0f1d781e02e8418a72da40cf6b027d9ce/FILE-ATTENTE.md) /
   [`DEFERRED-FEATURES.md`](https://github.com/superjojo79/FlowForge/blob/e91aa7b0f1d781e02e8418a72da40cf6b027d9ce/DEFERRED-FEATURES.md) pour ce sujet ; proposition : `connecteur-http-rest-service` (à confirmer
   en séquençant avec le reste de la file au moment de la Phase 1 `dev-requirements`).

---

## Implémentation — orchestration technique (TODO §112, issue #260)

Livré en complément du rôle SERVICE (§48) :

- **`baseUrl`** par instance : un appel ne donne plus qu'un `path` relatif (gabarit `{nom}` rempli par `pathParams`, chaque
  valeur encodée comme un seul segment, sans `/`, `\` ni contrôle), plus `query` encodée. Avec `baseUrl`, `url` est refusée,
  un chemin sans `/` initial, avec `//`, un segment fait seulement de points (même `..;x` ou `..%20`), `?`, `#`, espace,
  `\` ou un encodage de `/ \ . ; %`, d'un contrôle ou d'un octet UTF-8 sur-long (`%C0`, `%C1`) aussi. Les en-têtes de
  cadrage et de connexion fournis par l'appel sont refusés ; l'URL construite garde le schéma, l'hôte et le port de la base. Depuis un process, une instance à
  `baseUrl` n'accepte que l'entrée construite par `connectorRequest` (`ConnectorCallContext.requestBuiltByProcess`). Sans
  `baseUrl`, comportement d'avant (`url` absolue).
- **Instance « service seul »** (`webhookEnabled = false`) : les champs du webhook ne sont plus exigés par `validate()` ni marqués
  obligatoires dans le schéma ; `WebhookController` répond 404 avant toute authentification
  (`ConnectorInstanceData.acceptsWebhooks`). Absent ou vrai : comportement d'avant (D-CAPABILITY-SCOPE reste au niveau du type ;
  ce drapeau ne coupe que l'entrée).
- **`DELETE`**, sans corps. **`PATCH`**, avec corps comme `POST` et `PUT` (TODO §116).

## Implémentation — Basic et en-têtes d'instance (TODO §157)

- **`authMode = BASIC`** : `basicUsername` (sans `:` ni caractère de contrôle) et `basicPassword` (`PASSWORD`, chiffré) sont
  tous deux requis. Le serveur envoie `Authorization: Basic base64(utilisateur:mot de passe)` (UTF-8). `authHeaderValue` n'est
  jamais envoyé dans ce mode, et un `Authorization` fourni par l'appelant (`headers`) est supprimé, comme en OAuth2. Pas de
  rejeu sur `401`. **Exige `baseUrl`** (refus à l'enregistrement sinon).
- **Précédence de l'authentification (D-HTTP-AUTH-PRECEDENCE, issue #162)** : en `STATIC_HEADER`, un `authHeaderValue` non vide est
  envoyé tel quel et un `Authorization` de l'appelant (toute casse) est supprimé, comme en `BASIC` et OAuth2. `authHeaderValue` vide
  ou absent : pas d'authentification d'instance, l'`Authorization` de l'appelant est transmis.
- **`customHeaders`** (`SECRET_TEXTAREA`, chiffré) : objet JSON `{"Nom":"valeur"}` de 20 entrées au plus, ajouté à chaque appel
  SERVICE. Refusés à l'enregistrement : JSON non objet, nom hors RFC 7230, caractère de contrôle, `Host`, `Authorization`,
  en-têtes de cadrage et `Proxy-*` (contrôles partagés avec les `headers` de l'appelant : `checkHeader`). **L'instance prime** :
  un en-tête de même nom (insensible à la casse) fourni par l'appelant est ignoré sans erreur. **Exige `baseUrl`** s'il est non vide
  (pour vider : `{}`). Valeurs ASCII uniquement, 4096 caractères au plus chacune, 16384 pour le JSON entier (en-têtes d'instance seulement).

Tests de référence : `HttpRestConnectorTest.basicAuth_*`, `customHeaders_*`, `validate_customHeaders*`.

## Implémentation — `authHeaderValue` exige `baseUrl` (TODO §196, issue #328)

Un `authHeaderValue` non vide, réellement utilisé (`authMode` `STATIC_HEADER`, y compris par défaut — le mode de repli de l'absence de
`authMode`), exige `baseUrl` : sans elle l'URL est libre à chaque appel et le secret partirait vers l'hôte choisi par l'auteur du processus ou
du parcours. Refus à l'enregistrement par `ConnectorValidationException` (« authHeaderValue requires baseUrl so the secret cannot leave the
base host; set baseUrl and give a path instead of a url in processes and parcours »), sur tous les chemins qui passent par `validate` : API
(création et mise à jour, fusion du secret masqué comprise), écran, outils MCP (`dryRun` compris), import/promotion (le plan bloque l'entrée),
flavors, bilan de mise en service. Le message ne répète jamais la valeur. Non concernés : `authHeaderValue` vide ou absent (l'`Authorization`
de l'appelant passe), et un `authHeaderValue` ignoré en `BASIC` ou `OAUTH2_CLIENT_CREDENTIALS` (§157, §77).

À l'**exécution** (instance enregistrée avant la règle) : l'appel échoue avant toute résolution DNS — donc avant toute connexion — par
`IllegalStateException` qui dit de renseigner `baseUrl` ; la requête n'est jamais envoyée sans son en-tête. La garde couvre aussi une instance
`BASIC` ou à `customHeaders` non vide sans `baseUrl` (protégées jusqu'ici à l'enregistrement seulement). Validation, garde d'exécution et envoi
(`call`) partagent le prédicat `sendsStaticAuthHeaderValue` : le secret est envoyé pour tout mode qui n'est ni `OAUTH2_CLIENT_CREDENTIALS` ni
`BASIC` — un nom de mode hérité ou inconnu (`static_header`, `LEGACY`) compris — donc exactement cet ensemble exige `baseUrl`, sans divergence
possible entre les trois. Tous les chemins d'appel sortant
(délégué BPMN, exécution manuelle admin et M2M, opérations de contrat, lectures d'interface, étape connecteur d'un parcours) passent par
`HttpRestConnector.execute`. Le webhook entrant (`onEvent`) d'une instance existante continue de fonctionner, et une instance sans secret
d'instance garde l'URL absolue et transmet l'`Authorization` de l'appelant.

**Administrabilité d'une instance d'avant la règle** : la mise à jour (`ManageConnectorInstanceUseCaseImpl.update`) ne revalide la configuration
que si elle change, ou si l'instance passe de désactivée à activée. Désactiver (l'interrupteur de l'écran envoie `{"enabled": false}`) ou
renommer reste donc possible — sinon le webhook entrant d'une telle instance serait resté impossible à couper. Réactiver, ou modifier la
configuration, revalide et refuse aux mêmes conditions.

Aucune migration ni changeSet : l'URL correcte ne peut pas être devinée. Un administrateur repère les instances concernées (un `authHeaderValue`
sans `baseUrl`), ajoute `baseUrl` — la mise à jour partielle conserve le secret chiffré, sans le ressaisir — et remplace `url` par `path` et
l'entrée `connectorInput` par l'attribut littéral `flowable:connectorRequest` dans les processus et parcours (avec un `baseUrl`, un appel depuis
un processus n'accepte que `connectorRequest`, TODO §112 ; procédure dans le GUIDE-UTILISATEUR). Les dossiers déjà en cours gardent la définition
BPMN de leur démarrage : dès l'installation de cette règle, leur prochain appel construit sur `url` ou `connectorInput` échoue (incident), sans
`baseUrl` comme avec ; une relance rejoue la même définition et échoue de nouveau, aucune migration d'instances de processus n'existe — préparer la
bascule **avant d'installer la version**, par une seconde instance avec `baseUrl` (procédure du GUIDE-UTILISATEUR). Effacer le secret pour garder l'URL libre n'est pas possible : une valeur vide ou masquée est conservée par la fusion.

Tests de référence : `HttpRestConnectorTest.validate_authHeaderValue*`, `execute_instanceSecretWithoutBaseUrl_*`,
`execute_legacyAuthModeNameIsRefusedLikeStaticHeader`, `onEvent_webhookOfALegacyInstanceWithAuthHeaderValue_*` ;
`ConnectorAdminApiTest.createConnector_authHeaderValueWithoutBaseUrl_*`, `updateConnector_legacyAuthHeaderValueWithoutBaseUrl_*` ;
`McpToolCallIntegrationTest.defineConnectorInstance_refusesAuthHeaderValueWithoutBaseUrl` ;
`ImportConfigurationUseCaseImplTest.anHttpRestConnectorWithAuthHeaderValueButNoBaseUrlBlocksThePlan`.

## Implémentation — PATCH (TODO §116, issue #261)

`http-rest` envoie `PATCH` par Apache HttpClient 5 (version gérée par Spring Boot). L'URL garde le nom d'hôte d'origine :
le SNI et la vérification du certificat sont ceux du client. Le résolveur DNS ne renvoie que l'adresse déjà choisie par
`OutboundUrlGuard` (D-44), et seulement pour ce nom. Une redirection n'est pas suivie. Le client ne passe par aucun
proxy de la JVM. Le délai borne la connexion et la lecture du corps. Les jetons OAuth2, et ceux d'IMAP, de Graph et du
bus Azure qui réutilisent le même envoi, passent par
ce client. Les webhooks sortants restent sur `HttpURLConnection`.

Tests de référence : `HttpRestConnectorTest.execute_methodPatch_sendsPatchWithBody`, `PinnedHttpClientTest`.
- Correctif trouvé en chemin : `OutboundUrlGuard.PinnedEndpoint.requestUrl()` reconstruisait l'URL à partir des composants
  **décodés** (`%2F` redevenait `/`, `%26` `&`) ; elle garde désormais les composants bruts.

Tests de référence : `HttpRestConnectorTest` (section TODO §112), `OutboundUrlGuardTest.resolveSafe_keepsPercentEncodingOnPinnedUrl`,
`WebhookControllerTest.receive_serviceOnlyInstanceReturns404EvenWithAValidSecret`, `OnboardingOrchestrationExampleIT`.

## Implémentation — contrats d'opérations (TODO §158, issue #170)

Une instance `http-rest` peut porter un **contrat** : un catalogue d'opérations en JSON Schema. Domaine :
`be.myrmacta.domain.connector.contract` (`ConnectorOperation`, `ContractRules`, `SchemaSkeleton`) ; stockage JPA
`connector_contract` (révisions immuables, une active) ; validateur `networknt` sans chargeur de ressources.

- **Administration** : `GET/PUT /api/connectors/{id}/contract` (`dryRun`), `GET …/revisions[/{n}]`,
  `POST …/contract/import` (corps OpenAPI 3.0/3.1 brut, JSON ou YAML ; aperçu par défaut, `dryRun=false` pour figer ;
  filtres `tag`, `operationId`). Rapport : opérations reprises, écartées avec raison, avertissements, `servers`/`securitySchemes` ignorés.
  Le document est borné à 2 Mio en octets avant l'analyse, JSON comme YAML ; un `$ref` `#/components/…/` sans nom est refusé
  (`ConnectorValidationException`), pas une erreur technique.
- **Exécution** : `flowable:connectorOperation="<operationId>"` sur « Appeler un connecteur ». Méthode, chemin et type de contenu
  viennent du contrat ; `connectorRequest` produit `{pathParams, query, headers, body}`. Requête validée avant l'envoi
  (`contractRequestMode`, défaut `ENFORCE`), réponse validée après (`contractResponseMode`, défaut `WARN`). Le résultat garde
  `{status, body}` et ajoute `contract: {operation, valid, violations[{side, path, rule}]}` (chemin et mot-clé, jamais la valeur).
- **Déploiement** : l'opération doit exister dans le contrat actif de l'instance (référence composite `connectorOperations`).
- **Conception** : éditeur BPMN, `connectorOperation` est une liste tirée du contrat actif de l'instance choisie dans le bloc
  (source `connectorOperations`, `GET /api/connectors/{id}/contract`), saisie libre en repli ; le concepteur de parcours
  (spec 44 § 12) offre le même choix et compile vers ces mêmes attributs (#315). MCP (mode conception) :
  `list_connector_operations`, `describe_connector_operation`, `get_connector_contract`, `list_connector_contract_revisions`,
  `define_connector_contract`, `import_openapi_contract` (aperçu par défaut) ; mêmes cas d'usage que l'API d'administration.

Tests de référence : `ConnectorContractProcessIT` (vrai moteur), `ConnectorContractApiTest`, `OpenApiContractConverterTest` (documents hostiles).

## Implémentation — lectures exposées à l'interface applicative (TODO §168)

Une instance `http-rest` peut **exposer des lectures** à l'interface applicative d'une flavor (§167). Domaine :
`UiReads`, `ExecuteUiReadUseCaseImpl` (`be.myrmacta.domain.connector`), réduction `JsonResponseProjector` ; point d'appel
`UiReadController`.

- **Marquage** : clé `uiReads` de la configuration de l'instance, texte JSON `{"getClient": ["AGENTS"]}` (identifiant d'opération du
  contrat, codes de groupes d'utilisateurs). Seule une opération `GET` à réponse 2xx décrite par un schéma est appelable.
- **Appel** : `POST /api/connectors/{instance}/reads/{operationId}`, corps `{pathParams, query}`. Réponse `{status, body}` ; `body` est
  réduit au schéma de la réponse. 404 non exposé, 403 groupe, 400 entrée (clé non déclarée comprise), 502 service ou taille, 429 plafond.
- **Sécurité** : jamais d'appel direct du navigateur au service ; le contrat valide l'entrée en `ENFORCE` ; rien du service
  (en-têtes, erreurs) n'est relayé. Détails et limites : [§168](../decisions/168-lectures-exposees-a-l-interface-applicative.md).
- **Contrat redéfini** : activer une révision qui change une opération exposée (chemin, méthode, entrées, réponse, schémas atteints) n'est pas bloqué mais signalé : `exposedReadsRedefined` au `dryRun` du `PUT …/contract`, et `ui_read_redefined` au journal d'audit à l'activation.
