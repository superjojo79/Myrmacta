# §194 — Requêtes HTTP dans le parcours

> **Statut :** clos · point de premier niveau · [registre](README.md)

[x] clos (2026-12-30, issue [#315](https://github.com/superjojo79/Myrmacta/issues/315), lot 1 : ni minuteurs ni
déclencheurs — la suite de l'issue reste ouverte ; revue de sécurité du lot 1 arbitrée le même jour : contrôle des
secrets par arbre syntaxique, appel asynchrone, corrections d'écran).

**Constat.** L'étape CONNECTOR d'un parcours ne portait que `connectorInstanceId` (§88) : pointée vers une instance
`http-rest` à `baseUrl`, l'appel échouait à l'exécution (D-ORCH-BUILT-REQUEST-ONLY exige la requête construite par le
process), et l'opération du contrat (§158) ne pouvait pas être choisie — la limite était écrite noir sur blanc au
registre §112 et dans les guides.

**Décisions.**

- **D-PARCOURS-HTTP.** L'étape porte deux paramètres facultatifs, `connectorOperation`
  (`[A-Za-z][A-Za-z0-9_]{0,63}`) et `connectorRequest` (expression LC2 de 2 000 caractères au plus) ; le compilateur les
  écrit dans les attributs **existants** `flowable:connectorOperation` et `flowable:connectorRequest`, dans cet ordre
  après `connectorInstanceId`. Aucun chemin d'appel ni contrôle parallèle : la validation au déploiement existante
  s'applique telle quelle (liste blanche `connectorOperations` = `<instance>/<opération>`, règles de blocs) — un
  parcours est refusé là où le BPMN équivalent l'est, prouvé par un test d'intégration au vrai moteur (opération hors
  contrat refusée au déploiement). À l'**exécution**, les contrôles habituels de l'appel s'appliquent sans
  duplication : garde d'URL et résolution DNS bornée (`OutboundUrlGuard`, §44 — prouvées pour un parcours par les tests
  SSRF de `ParcoursConnectorProcessIT`, notamment la requête qui tente d'échapper au `baseUrl`), D-ORCH-BUILT-REQUEST-ONLY,
  authentification de l'instance.
- **Refus des secrets reconnus dans le parcours** (les secrets restent dans la configuration chiffrée du connecteur —
  le contrôle refuse des formes reconnues, il ne prouve pas l'absence de tout secret). La requête est analysée comme un
  **arbre syntaxique** (port du domaine, revue H1 : la regex était contournable — concaténation `'Author' & 'ization'`,
  échappement unicode, commentaire), pas par découpage textuel. La **racine** est un objet littéral simple (un
  regroupement, un prédicat, un tri ou une condition qui la choisit est refusé) ; au **premier niveau**, chaque clé est
  un littéral d'une liste fermée (`method`, `path`, `pathParams`, `query`, `headers`, `body`, `url` ; avec une
  opération, seulement les arguments du contrat — l'exécution les refuse déjà). Sous `headers` (premier niveau
  seulement), chaque nom doit être un littéral : un nom calculé, ou un objet `headers` calculé, est refusé ; un nom
  d'authentification ou de session (`Authorization`, `Proxy-Authorization`, `Cookie`, `Set-Cookie`, en-têtes de clé
  d'API usuels) est refusé quelle que soit la valeur. Une `url` littérale ou en partie littérale est refusée avec
  identifiants ou paramètre de secret — un paramètre n'accepte que la valeur lue du contexte qui le suit (`dossier`,
  `variables`, `connectorResult`, `now`). Partout dans
  l'arbre (tableau, parenthèses, appel, condition, `$merge` — les valeurs calculées portent leurs enfants), chaque clé
  d'objet est un littéral et une clé de secret courante (`password`, `client_secret`, `secret`, `secret_key`,
  `private_key`, `api_key`, `apikey`, `access_token`, `refresh_token`, `token`) est refusée si sa valeur contient un
  littéral — texte, nombre ou booléen — sans rien lire du contexte (`dossier`, `variables`, `connectorResult`,
  `now`). Le contrôle vise les **clés** (une
  valeur qui mentionne `cookie` ou `git://x@y` passe ; `{'body': {'secret': 'false'}}` est refusé : la valeur d'une
  clé de secret n'est pas lue), refuse les **formes reconnues** et le message nomme l'étape et la clé, jamais la
  valeur. La même fonction s'applique à l'enregistrement, à la compilation et à l'import ; un parcours existant reste
  lisible après un refus, et l'import bloque l'entrée fautive. L'écran affiche que les secrets se règlent dans le
  connecteur.
- **Appel asynchrone, un seul envoi** (revue H2 : rejeu d'un `POST` prouvé — trois complétions = trois `POST`). L'étape
  CONNECTOR qui porte une opération ou une requête est compilée `flowable:async="true"`, comme l'activité qui la
  suit directement (la règle du GUIDE-CONCEPTION-BPMN). Un échec en aval échoue dans son propre job : le `POST` n'est
  jamais rejoué. L'échec de l'appel lui-même n'est **pas retenté** : le compilateur pose
  `flowable:failedJobRetryTimeCycle` à `R1/PT0S` sur la seule étape d'appel — un seul envoi (pas de nouvelle tentative
  automatique après un échec), puis lettre morte visible en incident et relançable à la main depuis l'interface
  d'administration des incidents ; la relance renvoie le `POST`. Un arrêt du serveur pendant l'appel, ou un verrou
  de job expiré, peut néanmoins réexécuter l'étape : ce cas n'est pas testé. Les étapes sans opération ni requête, y
  compris celles qui les suivent, restent octet pour octet identiques.
- **Mappage des sorties** : l'étape « Renseigner des champs » existante lisant `connectorResult.json` suffit (§88) ; un
  bouton « Mapper les sorties de cette étape » l'insère juste après l'appel. Écartées : un mappage propre à l'étape
  CONNECTOR (dupliquerait MAP_FIELDS) et un mappage automatique (le contrat ne décrit pas les champs du dossier).
- **Affichage** : l'opération ne s'affiche que si l'instance choisie a un contrat actif — une valeur déjà enregistrée
  reste visible et corrigible, une opération disparue du contrat s'affiche « hors contrat » ; la requête s'affiche pour
  une instance `http-rest` **ou de type inconnu** (lecture refusée — revue M4 : on ne masque pas la requête sur un type
  qu'on ne peut pas lire). Changer d'instance efface l'opération sur l'événement de changement du sélecteur (revue M1 :
  pas de comparaison d'identifiants mémorisés, qui effaçait l'opération d'une étape renommée) ; la requête écrite reste
  avec un indice qu'elle visait l'instance précédente (revue B3), et un rechargement vide les caches d'instances.
  « Mapper les sorties » garde `next` à `null` s'il l'était, et supprimer une étape ne laisse aucune référence morte
  (revue M2).

**Limites.** Le contrôle des secrets refuse les formes reconnues, pas tout secret possible : `headers` et `url` ne
sont contrôlés qu'au premier niveau de la requête (plus bas, seule la règle des clés de secret s'applique), la valeur
d'une clé ordinaire n'est pas inspectée au-delà de cette règle, et une URL entièrement calculée n'est pas analysée
(la requête reste bornée à 2 000 caractères). Deux formes passent aussi (relecture de sécurité, issue séparée si
besoin) : un littéral accolé à une lecture sous une clé de secret (`{'body': {'password': 's3cr' &
dossier.fields.x}}` — la valeur lit aussi le dossier), et un nom de paramètre d'URL coupé en deux littéraux
(`'?api_' & 'key=…'`) ; les listes de noms (en-têtes, clés, paramètres) ne sont pas exhaustives. À l'exécution :
l'authentification de l'instance ne prime sur
l'en-tête `Authorization` de l'appelant **que si l'instance en a une** — en `STATIC_HEADER` sans valeur, celui de
l'appelant est transmis (revue B1) ; les en-têtes `Proxy-*` et de cadrage sont refusés (§157), et un champ sensible
n'est jamais lisible par une expression (§112). La lecture de l'instance (`GET /api/connectors/{id}`) est
`TENANT_ADMIN` : un `WORKFLOW_ADMIN` voit la requête si une valeur est déjà enregistrée ou si le type est inconnu
(revue M4 — l'accès refusé ne masque pas le champ).

**Impacte :** `ParcoursCompiler`, `ConnectorRequestSecrets`, `RequestNode`/`ConnectorRequestParser` (port du domaine),
`JsonataConnectorRequestParser` (`AstInspector`), `ParcoursTools` (description MCP), `ParcoursStepsEditor.vue`,
`api/admin.ts` (`getConnector`), i18n ; specs 44 (§12) et 18 (renvoi), GUIDE-UTILISATEUR, GUIDE-CONCEPTION-BPMN,
registre §112 (renvoi), `identifiants.md`.

**Tests.** `ParcoursCompilerTest` (attributs produits, XML d'avant #315 figé octet pour octet, requête trop longue ou
opération mal formée refusée, formes de secret reconnues refusées sans répéter la valeur — y compris dans un tableau,
des parenthèses, un appel, une condition ou un `$merge` —, liste blanche du premier niveau, asynchrone de l'appel et de
son successeur, `R1/PT0S` posé sur la seule étape d'appel) ; `JsonataConnectorRequestParserTest` (arbre : objet,
concaténation, nom calculé, erreur neutre ; contre-vérification N1 — les clés vues par l'analyse couvrent celles que le
moteur produit sur chaque contournement connu ; validation bornée du moteur appliquée à la requête) ;
`ParcoursConnectorProcessIT` (vrai moteur, faux serveur local sur `ConnectorContractProcessIT` : la requête construite
part, la réponse se mappe dans le dossier ; l'opération hors contrat est refusée au déploiement ; un échec en aval est
un incident sans rejeu du `POST` ; un appel en échec n'est envoyé qu'une fois puis devient un incident relançable par
la vraie interface d'incidents (`/api/admin/incidents`), la relance renvoie le `POST` ; une requête imbriquée à
saturation est refusée proprement à l'enregistrement ; l'enregistrement refuse un nom d'en-tête calculé et garde le
parcours lisible ; le parcours passe par la compilation puis la publication réelles) ; `ParcoursArtifactsTest`
(l'import bloque une requête trop imbriquée sans erreur) ; `ParcoursView.spec.ts` (opérations proposées,
effacement au changement d'instance, renommage sans effacement, indice de requête périmée, requête visible quand le type
est inconnu, rechargement des caches, mappage inséré et suppressions sans référence morte, charge enregistrée) ;
`e2e/pilotage-mise-en-service.spec.ts` E2E-SETUP-5.
