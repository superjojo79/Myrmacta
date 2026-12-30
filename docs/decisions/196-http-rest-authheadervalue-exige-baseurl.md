# §196 — http-rest : authHeaderValue exige baseUrl

> **Statut :** clos · point de premier niveau · [registre](README.md)

[x] clos (2026-12-30, issue [#328](https://github.com/superjojo79/Myrmacta/issues/328)). Prolonge [§157](157-http-rest-authentification-basic-et-en-tetes-d-instance.md)
(D-HTTP-BASIC, D-HTTP-INSTANCE-HEADERS), qui avait laissé `authHeaderValue` inchangé, et [§112](112-orchestration-technique-requete-construite-par-le-bpmn.md)
(D-ORCH-BASEURL).

**Constat.** Une instance `http-rest` en `STATIC_HEADER` (mode par défaut) pouvait porter un `authHeaderValue` sans `baseUrl` : l'URL étant alors
libre à chaque appel, l'auteur d'un processus ou d'un parcours choisissait l'hôte public qui recevait le secret. `BASIC` et `customHeaders`
exigeaient déjà `baseUrl` pour cette raison (§157) ; le point ouvert « `authHeaderValue` reste inchangé » est fermé ici.

**D-HTTP-STATIC-AUTH-BASEURL.** À l'enregistrement, un `authHeaderValue` non vide, réellement utilisé (`authMode` `STATIC_HEADER`, y compris par
défaut) et sans `baseUrl` est refusé par `ConnectorValidationException`, avec un message qui ne répète jamais la valeur. La règle s'applique sur
tous les chemins qui passent par `validate` : API (`ManageConnectorInstanceUseCaseImpl`, fusion de mise à jour comprise), écran (même API),
outils MCP (`define_connector_instance`, y compris `dryRun`), import/promotion de configuration (le plan bloque l'entrée, le message est
tronqué et ne répète pas la valeur), flavors (même import) et bilan de mise en service (`CONNECTOR_INCOMPLETE`). Un `authHeaderValue` vide ou
absent reste possible sans `baseUrl` (pas de secret d'instance : un `Authorization` de l'appelant est transmis), et un `authHeaderValue` ignoré
(`BASIC`, `OAUTH2_CLIENT_CREDENTIALS`) ne bloque pas l'enregistrement — le jeton OAuth2 ne part déjà que vers `oauthAllowedHosts` (§77).

**Revue adversariale (contre-retour).**
1. *Administrabilité.* La mise à jour d'une instance ne revalide sa configuration que si celle-ci change, ou si l'instance passe de désactivée à
   activée (`ManageConnectorInstanceUseCaseImpl.update`). Désactiver (l'interrupteur de l'écran envoie `{"enabled": false}`) ou renommer une
   instance d'avant la règle reste donc possible — sans cela, son webhook entrant serait resté impossible à couper. Réactiver, ou toucher à la
   configuration, revalide et refuse aux mêmes conditions. Restaurer une instance supprimée ne revalide pas (comportement d'avant) : la garde
   d'exécution refuse alors ses appels sortants.
2. *Prédicat partagé.* Validation, garde d'exécution et envoi (`call`) partagent `sendsStaticAuthHeaderValue` : l'instance envoie son
   `authHeaderValue` pour tout mode qui n'est ni OAuth2 ni BASIC — un nom de mode hérité ou inconnu (`static_header`, `LEGACY`) compris, comme
   `call` le fait. Ce qui est couvert à l'envoi est exactement ce qui exige un `baseUrl` ; les trois ne peuvent plus diverger.

**Garde d'exécution** (instances déjà en base dans cet état, enregistrées avant la règle) : l'appel sortant échoue **avant toute résolution DNS**
(donc avant toute connexion) par `IllegalStateException`, avec un message qui dit de renseigner `baseUrl` ; la requête n'est jamais envoyée sans
son en-tête d'authentification. La garde couvre aussi `BASIC` et `customHeaders` sans `baseUrl`, qui n'étaient protégés qu'à l'enregistrement :
une instance existante dans un de ces états est refusée aux mêmes conditions. Tous les chemins d'appel sortant passent par
`HttpRestConnector.execute` (délégué BPMN, exécution manuelle admin et M2M, opérations de contrat, lectures d'interface, étape connecteur d'un
parcours). Le webhook entrant d'une instance existante (`onEvent`) n'est pas concerné : il continue de fonctionner ; une instance sans secret
d'instance garde le comportement d'avant (URL absolue, `Authorization` de l'appelant transmis).

**Aucune migration, aucun changeSet** : l'URL correcte ne peut pas être devinée. Mise à niveau de l'administrateur (voir le GUIDE-UTILISATEUR) :
repérer les instances `http-rest` dont la configuration porte un `authHeaderValue` (ou `basicPassword`, `customHeaders`) sans `baseUrl`, leur
ajouter un `baseUrl` — la mise à jour partielle conserve le secret chiffré, l'administrateur ne le ressaisit pas — puis remplacer `url` par
`path` et l'entrée `connectorInput` par l'attribut littéral `flowable:connectorRequest` dans les processus et parcours qui les appellent (avec
un `baseUrl`, un appel depuis un processus n'accepte que `connectorRequest`, §112). **Dossiers en cours** : ils gardent la définition BPMN sur
laquelle ils ont démarré ; dès l'installation de cette règle, leur prochain appel construit sur `url` ou `connectorInput` échoue et crée un
incident, sans `baseUrl` (garde d'exécution) comme avec (`url` refusée, §112). Relancer l'incident rejoue la même définition et échoue de
nouveau ; il n'existe pas de migration d'instances de processus. La bascule se fait donc **avant d'installer la version** : seconde instance avec
`baseUrl`, processus republiés vers elle, dossiers en cours laissés à finir sur l'ancienne (procédure du GUIDE-UTILISATEUR). Effacer le secret pour garder l'URL libre n'est pas
possible aujourd'hui : une valeur vide ou masquée est conservée par la fusion (comportement d'avant ce point, inchangé ici) ; désactiver ou
renommer l'instance reste possible (voir la revue adversariale).

**Impacte :** `HttpRestConnector` (validate, garde d'exécution, envoi — prédicat partagé, aide du champ),
`ManageConnectorInstanceUseCaseImpl` (revalidation conditionnelle), i18n `connector-catalog*.properties`,
`docs/specs/06-connecteurs.md`, `docs/specs/18-connecteur-http-rest-service.md`,
`docs/guides/GUIDE-UTILISATEUR.md`, guide MCP `design-guide.md`, skill `myrmacta-design-connectors`, registre §112 et §157 (renvois),
[identifiants.md](identifiants.md).

**Tests.** `HttpRestConnectorTest` (refus à l'enregistrement par défaut et explicite, message sans la valeur, non-refus quand le secret n'est pas
réellement utilisé, garde d'exécution avant résolution DNS pour `STATIC_HEADER`/`BASIC`/`customHeaders` et pour un nom de mode hérité
`static_header`/`LEGACY`, comportement inchangé sans secret, webhook entrant d'une instance existante) ; `ConnectorAdminApiTest` (refus API sans
répéter la valeur, mise à jour partielle : ajout de `baseUrl` sans ressaisir le secret, secret non effaçable, désactivation et renommage d'une
instance d'avant la règle, réactivation et changement de configuration refusés) ; `McpToolCallIntegrationTest` (refus via
`define_connector_instance`, masquage) ; `ImportConfigurationUseCaseImplTest` (plan BLOCKED sans répéter la valeur, CREATE avec `baseUrl`).
