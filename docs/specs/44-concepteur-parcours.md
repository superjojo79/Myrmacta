# Concepteur de parcours compilé en BPMN (LC5)

> **Statut : livré (TODO §88, 2026-10-01) — décisions D-PARCOURS-* dans `docs/decisions/roadmap-2026/DECISIONS.md`.** Sous-lot
> **LC5** `concepteur-parcours` de la couche low-code (D0 = C, [31](31-positionnement-produit.md),
> rang 5). **Dépend de LC1** ([39](39-palette-metier-bpmn.md)) **et LC2**
> ([40](40-langage-expression-metier.md)). À affiner en `dev-lifecycle` Phase 1.

---

## 1. Constat vérifié (`main` @ `e3985fe`)

| Élément | Constat | Preuve |
|---|---|---|
| Modélisation | BPMN seul, via `bpmn-js` ou upload | `/admin/bpmn-editor`, `/admin/workflow-types` |
| Brouillons | `BpmnDraft` persisté | table `bpmn_draft` |
| Statuts | `statusDefinitions` portés par la configuration de workflow | `workflow_type_config` |
| Validation | Parseur BPMN + scanner de surfaces UEL au déploiement | §57, §69 |

## 2. Objectif

Une vue **par étapes**, lisible par un métier : une suite d'étapes, chacune avec son responsable,
ses validations, ses conditions de passage et ses actions (document, notification, connecteur,
portail, décision DMN). La vue **génère le BPMN** ; Flowable reste le moteur ; l'éditeur BPMN
reste disponible pour les experts.

## 3. Périmètre à poser (Phase 1)

- **Modèle de parcours** : nouvel artefact du domaine (étapes, transitions, actions = briques de
  LC1, conditions = expressions LC2).
- **Compilation** : parcours → BPMN déterministe, validé par le parseur existant ; aucun XML
  que le parseur refuserait.
- **Aller-retour** (point dur) : un BPMN retouché à la main ne se relit pas toujours en parcours.
  Options : verrouiller un workflow dans un mode, ou conversion à sens unique (parcours → BPMN).
- **Expressivité** : parallélisme, boucles de correction, délais, escalades — lesquels dans la
  première tranche.
- **Visualisation** : l'instance en cours reste affichée en BPMN coloré (existant) ou aussi en
  vue parcours.

## 4. Coutures

Nouveau stockage de parcours (brouillon + versions), use case de compilation, déploiement via le
chemin existant, écran dédié. Aucune modification du moteur ni de l'allowlist.

## 5. Exposition MCP

`define_parcours` (brouillon), `compile_parcours` (retourne le BPMN sans déployer), publication
selon D-MCP-LC-PUBLISH. Avec une conversion à sens unique, l'agent n'édite que le parcours.
Voir [46](46-exposition-mcp-couche-low-code.md) §4.

## 6. Risques

- Coût élevé (taille L) et dette de double représentation.
- Attentes irréalistes : le parcours ne couvrira pas tout BPMN.

## 7. Décisions à trancher

1. **D-PARCOURS-ROUNDTRIP** — verrouillage par mode ou conversion à sens unique.
2. **D-PARCOURS-SCOPE** — constructions supportées dans la première tranche.
3. **D-PARCOURS-VIEW** — suivi des instances en vue parcours ou seulement en BPMN.

## 8. Documentation impactée

`docs/guides/GUIDE-UTILISATEUR.md` (nouvel écran), `docs/guides/GUIDE-CONCEPTION-BPMN.md` (lien parcours / BPMN),
`14-edition-bpmn.md`.

## 9. Réutilisation par l'assistant de mise en service (§187)

L'assistant (`/admin/setup`) édite le parcours dont la clé est la `workflowKey` du type, avec le même composant d'étapes
(`ParcoursStepsEditor.vue`), puis le compile et publie le brouillon. La réponse de compilation porte `draftUpdatedAt`.
La compilation garde les observateurs de la configuration de workflow existante.

L'étape « Notifier » de l'éditeur propose le destinataire (`notificationTo` : adresse, `dossierField:`, `variable:`), le
gabarit, sa langue et sa variante, ou l'objet et le message (§188). Un gabarit impose le canal `EMAIL` seul. Les listes de
modèles ajoutent à ceux en service ceux qui n'ont qu'un brouillon ; la publication exige toujours un modèle actif.

Une connexion (`connectorInstanceId`) et une table de décision (`decisionTableReferenceKey`) se créent aussi depuis les
étapes de l'assistant (§189). L'aperçu d'un parcours qui cite une table non publiée répond `problem`, sans erreur serveur.

## 10. Fin du parcours (§190)

`next`, `defaultNext` et la cible d'une branche acceptent `end`. La fin du processus clôt le lien dossier/workflow
(spec 05). `closeDossierOnEnd` ajoute avant la fin une étape `closeDossierAtEnd` (identifiant réservé) qui passe le
dossier à `CLOTURE` ; `allowedDossierStatuses` ne doit alors pas contenir `DRAFT`.

## 11. Saisie et connexions dans l'assistant (§191)

La saisie du dossier, des documents, des notifications et des étapes survit au changement d'onglet (`KeepAlive`). Des
étapes non enregistrées bloquent la mise en service et le départ de l'assistant se confirme. Une connexion entrante reçoit
`processKey` et `dossierTypeCode` du type.

## 12. Requêtes HTTP dans le parcours (#315, lot 1)

L'étape « Appeler un connecteur » porte, au-delà de `connectorInstanceId`, deux paramètres facultatifs :
`connectorOperation` (identifiant d'une opération du contrat actif de l'instance, `[A-Za-z][A-Za-z0-9_]{0,63}`) et
`connectorRequest` (**expression** LC2 de 2 000 caractères au plus, pas un JSON figé : ses valeurs acceptent les
formules, ses clés sont des littéraux). Avec une opération, elle ne produit que `pathParams`, `query`, `headers` et `body` ; sans
opération, elle porte aussi `method` et `path` — ou `url` pour une instance sans `baseUrl`. Le compilateur les écrit
dans les attributs **existants** `flowable:connectorOperation` et `flowable:connectorRequest` : aucun chemin d'appel
ni contrôle parallèle n'est créé. **Au déploiement**, la validation existante s'applique telle quelle (liste blanche
`connectorOperations` = `<instance>/<opération>`, règles de blocs) : un parcours est refusé là où le BPMN équivalent
l'est. **À l'exécution**, les contrôles habituels de l'appel s'appliquent : garde d'URL (`OutboundUrlGuard`),
D-ORCH-BUILT-REQUEST-ONLY, en-têtes `Proxy-*` refusés, et authentification de l'instance — laquelle ne prime sur
l'en-tête `Authorization` de l'appelant que si l'instance en a une ; en `STATIC_HEADER` sans valeur, celui de
l'appelant est transmis. Un parcours enregistré sans ces paramètres compile octet pour octet comme avant (test figeant
le XML produit).

Aucun secret ne s'écrit dans le parcours : il reste dans la configuration du connecteur, et l'écran le dit. La requête
est analysée comme un **arbre syntaxique** (un port du domaine, le même analyseur que l'évaluation des expressions),
pas par un découpage textuel : un nom construit par concaténation, un échappement unicode ou un commentaire ne décale
plus le contrôle. Il refuse les **formes reconnues** — pas tout secret possible — et le message nomme l'étape et la
clé, jamais la valeur :

- la **racine** est un objet littéral simple : un regroupement `{…}{…}`, un prédicat, un tri ou une condition qui
  choisit l'objet est refusé — ses clés ne pourraient pas toutes être lues avant l'exécution ;
- au **premier niveau**, chaque clé est un littéral pris dans une liste fermée : `method`, `path`, `pathParams`,
  `query`, `headers`, `body`, `url` — et avec une opération, seulement les arguments du contrat (`pathParams`,
  `query`, `headers`, `body` : la méthode et le chemin viennent du contrat, l'exécution les refuse déjà). La casse
  canonique fait partie du contrat : `{'Path': '/users'}` est refusé, `Path` serait ignoré à l'exécution ;
- sous `headers` (premier niveau seulement), chaque nom est un littéral : un nom calculé, ou un objet `headers`
  lui-même calculé, est refusé ; un nom d'authentification ou de session (`Authorization`, `Proxy-Authorization`,
  `Cookie`, `Set-Cookie` et les en-têtes de clé d'API usuels, sans tenir compte de la casse) est refusé quelle que
  soit la valeur ;
- `url` (premier niveau seulement) : identifiants (`schéma://…@…`) refusés sur les parties littérales ; un paramètre
  de secret (`access_token`, `api_key`, `apikey`, `client_secret`, `password`, `refresh_token`, `secret`,
  `secret_key`, `private_key`, `token`) n'accepte que la valeur lue du contexte qui le suit (`dossier`, `variables`,
  `connectorResult` — le résultat d'un appel précédent — ou `now`) — `?api_key=` suivi d'une lecture passe, suivi
  d'un littéral ou de rien est refusé ;
- **partout dans l'arbre** — y compris dans un tableau, un bloc entre parenthèses, un appel, une condition ou un
  `$merge`, dont les valeurs calculées portent leurs enfants — chaque clé d'objet est un littéral (une clé calculée
  pourrait s'évaluer en nom de secret), et une clé de secret courante (`password`, `client_secret`, `secret`,
  `secret_key`, `private_key`, `api_key`, `apikey`, `access_token`, `refresh_token`, `token`) est refusée si sa
  valeur contient un littéral — texte, nombre ou booléen — sans rien lire du contexte (`dossier`, `variables`,
  `connectorResult`, `now`) ; une valeur lue passe, le parcours ne la porte pas.

Seules les **clés** sont visées : `{'body': {'category': 'cookie'}}` ou `{'body': {'note': 'see git://x@y'}}` passent —
et donc `{'body': {'secret': 'false'}}` est refusé : le contrôle ne lit pas la valeur d'une clé de secret, même pour
écrire « false ». La même fonction s'applique à l'enregistrement, à la compilation et à l'import ; un parcours
existant reste lisible après un refus, et l'import bloque l'entrée fautive sans erreur. Limites assumées :
`headers` et `url` ne sont contrôlés qu'au premier niveau — plus bas, `headers` n'est qu'une clé ordinaire et seule la
règle des clés de secret s'applique — et la valeur d'une clé ordinaire n'est pas inspectée au-delà de cette règle.
Deux formes passent aussi (relecture de sécurité, issue séparée si besoin) : un littéral accolé à une lecture sous une
clé de secret (`{'body': {'password': 's3cr' & dossier.fields.x}}` — la valeur lit aussi le dossier), et un nom de
paramètre d'URL coupé en deux littéraux (`'?api_' & 'key=…'`). Les listes de noms (en-têtes, clés, paramètres) ne sont
pas exhaustives. La documentation ne promet que le refus des formes reconnues, jamais l'absence de tout secret.

Une étape qui porte une opération ou une requête est compilée **asynchrone** (`flowable:async="true"`), comme
l'activité qui la suit directement (question, décision, attente, clôture ou fin) : un échec en aval échoue dans son
propre job et ne rejoue jamais l'appel — un `POST` n'est pas rejoué sans décision humaine. L'échec de l'appel
lui-même n'est **pas retenté** : le compilateur pose `R1/PT0S` (`flowable:failedJobRetryTimeCycle`) sur la seule étape
d'appel — un seul envoi (pas de nouvelle tentative automatique après un échec), puis lettre morte visible comme
incident dans l'administration, relançable à la main. Un arrêt du serveur pendant l'appel, ou un verrou de job expiré,
peut néanmoins réexécuter l'étape : ce cas n'est pas testé. La
relance manuelle **renvoie le `POST`** : après un délai dépassé, vérifier d'abord chez le destinataire si le premier
appel a abouti. Un BPMN écrit à la main garde les trois tentatives par défaut s'il ne pose pas cet élément. Les étapes
sans opération ni requête, y compris celles qui les suivent, restent octet pour octet identiques.

L'opération ne s'affiche que si l'instance choisie a un contrat actif (une valeur déjà enregistrée reste visible et
corrigible), la requête si l'instance est `http-rest` — ou de type inconnu, quand la lecture de l'instance est refusée.
Changer d'instance efface l'opération devenue sans objet, sur l'événement de changement du sélecteur ; la requête
écrite reste, avec un indice qu'elle visait l'instance précédente, jusqu'à ce qu'elle soit retouchée. Le mappage des
sorties reste l'étape « Renseigner des champs » existante lisant `connectorResult.json` (§88) : un bouton « Mapper les
sorties de cette étape », sur une étape qui porte une opération ou une requête, l'insère juste après l'appel — la
solution la plus simple, puisqu'un connecteur appelé expose déjà son résultat à l'étape suivante ; le `next` de l'étape
insérée reste `null` s'il l'était, et supprimer une étape ne laisse aucune référence morte (le `next` explicite vise
le successeur de l'étape supprimée, les `branches` et `defaultNext` sont vidés — l'utilisateur choisit).

Tests de référence : `ParcoursCompilerTest` (attributs produits, XML d'avant figé octet pour octet, refus des formes
de secret reconnues, asynchrone de l'appel et de son successeur), `JsonataConnectorRequestParserTest` (arbre ;
contre-vérification : les clés vues par l'analyse couvrent celles que le moteur produit sur chaque contournement
connu), `ParcoursConnectorProcessIT` (vrai moteur et faux serveur local : la requête construite part, la réponse se
mappe ; une opération hors contrat est refusée au déploiement ; un échec en aval n'escalade jamais en rejeu du
`POST` ; un appel en échec n'est envoyé qu'une fois puis devient un incident relançable par la vraie interface
d'incidents ; une requête imbriquée à saturation est refusée proprement à l'enregistrement ; le parcours passe par la
compilation puis la publication réelles), `ParcoursArtifactsTest` (l'import bloque une requête trop imbriquée sans
erreur), `ParcoursView.spec.ts` (opérations proposées, effacement au changement d'instance, indice de requête
périmée, mappage inséré et suppressions sans référence morte, requête visible quand le type d'instance est inconnu)
et `e2e/pilotage-mise-en-service.spec.ts` (E2E-SETUP-5).

## 13. Rappel et expiration sur une question (#315, lot 2)

Sur les étapes **QUESTION** et **EXTERNAL** seulement, deux paramétrages facultatifs, dans le même bloc replié
« Rappel et expiration » de l'éditeur :

- **Rappel** : `reminderAfter` (durée ISO 8601, même grammaire et même contrôle que `duration` de l'étape WAIT),
  `reminderTo` (même grammaire de destinataire que `notificationTo` : adresse littérale, `dossierField:<nom>`,
  `variable:<nom>` — seule la grammaire des sources est contrôlée, jamais le format d'une adresse littérale),
  `reminderSubject`, `reminderBody`. Sans objet ni corps, le compilateur émet des **textes littéraux par défaut**
  sensibles et sans donnée sensible : objet « Rappel : <libellé de l'étape> » (tronqué à la limite du champ), corps
  « Une réponse à l'étape « <libellé de l'étape> » est attendue. » — aucune variable de processus ne fournit l'objet,
  le corps, le `userId` ou le `payload` du rappel. Le compilateur produit un `boundaryEvent` **non
  interrompant** (`cancelActivity="false"`) à `timeDuration` **littérale**, suivi de la brique « Notifier » existante
  (`notificationDispatchTask`, canaux `EMAIL` littéraux) puis d'une **fin propre au rappel** (`<etape>ReminderEnd`) :
  la branche du rappel ne rejoint jamais le chemin principal. **Un seul** rappel, sans répétition.
- **Expiration** : `timeoutAfter` (durée ISO 8601) et `timeoutNext` (identifiant d'étape ou `end`), **toujours
  ensemble** — l'un sans l'autre est refusé. Le compilateur produit un `boundaryEvent` **interrompant**
  (`cancelActivity="true"`) à `timeDuration` littérale, suivi d'un **saut asynchrone** — un `intermediateThrowEvent`
  `<etape>TimeoutThen` marqué `flowable:async="true"` — qui rejoint la cible : l'interruption est validée dans la
  transaction du minuteur, la suite part dans son propre job (relecture lot 2). `timeoutNext` devient une **vraie
  arête du graphe** :
  atteignabilité et boucles la parcourent, mais elle ne prouve pas qu'une sortie normale existe (l'« issue sans
  sortie » se juge sur les arêtes normales seules). Quand un rappel existe aussi, sa durée doit **précéder**
  l'expiration (comparaison des durées ISO quand elles sont comparables). Le compilateur **avertit** quand une
  décision joignable depuis la cible de l'expiration lit une variable produite uniquement par l'étape qui expire :
  sur ce chemin, la variable n'est jamais posée et l'aiguillage échouerait à l'exécution — devenu un incident
  relançable, pas une passerelle bloquée en silence.

Aucune brique nouvelle : le delegate `notificationDispatchTask` existant, aucun élargissement de liste blanche ni du
scanner — la `timeDuration` **littérale** passe les contrôles existants, prouvé par un déploiement réel dans les tests
d'intégration. Les identifiants produits (`<etape>Reminder`, `<etape>ReminderNotify`, `<etape>ReminderEnd`,
`<etape>Timeout`, `<etape>TimeoutThen`) sont vérifiés sans collision avec les identifiants d'étapes et les clés de
processus existantes. Un
parcours enregistré sans minuteurs compile **octet pour octet** comme avant (test figeant le XML produit), et une
nouvelle version compilée ne touche pas les instances en cours (elles gardent leur définition).

**Exécution, prouvé sur le vrai moteur** (`ParcoursTimerProcessIT`, déploiement par la vraie API, démarrage par le
vrai chemin applicatif) :

- le rappel sonne **sans interrompre** la tâche : un seul e-mail, la tâche reste ouverte, la fin du parcours attend
  la tâche **et** la fin de la branche du rappel ;
- l'expiration **interrompt** : la tâche disparaît **dans la transaction du minuteur**, puis la suite part dans son
  **propre job asynchrone** (`<etape>TimeoutThen`) et rejoint `timeoutNext` ; le parcours finit et le lien
  dossier/workflow se clôt ; si `timeoutNext` vaut `end` avec la clôture demandée, le dossier passe `CLOTURE` ;
- **un échec en aval de l'expiration ne l'annule plus** (relecture lot 2) : l'interruption est déjà validée, la
  tâche fermée ne réapparaît pas, et l'échec devient un **incident visible et relançable** (état `RETRYING`, puis
  lettre morte `INCIDENT` rejouable par `POST /api/workflow-links/{id}/incidents/{jobId}/retry`) — ce n'est pas une
  passerelle bloquée en silence. Quand la cible est un appel CONNECTOR, la règle d'**une seule tentative** (§194)
  tient : un échec en aval ne rejoue jamais le `POST` ;
- une réponse du tiers qui arrive pendant que la cible de l'expiration s'exécute reste **refusée** : la tâche est
  fermée dans la transaction du minuteur, la réponse tardive reçoit le refus neutre ;
- une tâche traitée avant l'échéance ne laisse **aucun minuteur** derrière elle ;
- l'échec d'envoi du rappel : le déclenchement de la bordure et l'envoi forment **une seule transaction** — l'échec
  annule les deux, le jeton du rappel ne s'installe jamais. L'échec est visible comme incident (`RETRYING`, message
  réservé aux administrateurs), le moteur retente et chaque tentative n'envoie l'e-mail qu'**une fois** ; la tâche
  principale reste traitable et le parcours finit quand même (le lien se clôt, le workflow suivant peut démarrer) ;
  le job en échec part avec l'instance à sa fin ;
- sur une étape EXTERNAL, l'expiration **révoque le lien portail** (raison `TASK_GONE`, test `ParcoursTimerPortalIT`
  avec le portail activé) et la réponse tardive du tiers — consultation comme soumission — reçoit le refus neutre ;
  la révocation tient même si la cible de l'expiration échoue ensuite.

**Écran** : le bloc « Rappel et expiration » n'existe que sur QUESTION et EXTERNAL, replié par défaut et ouvert quand
un minuteur est réglé ; la durée se saisit en nombre + unité (minutes, heures, jours) avec le repli ISO 8601 toujours
visible et modifiable ; le destinataire se choisit dans les listes habituelles (champs du type, variables du
parcours) ; `timeoutNext` est vidé comme un `defaultNext` quand sa cible est supprimée, et une durée d'expiration
restée **sans cible** affiche sur l'étape l'avertissement « ce qui manque » au lieu d'un refus sans repère à
l'enregistrement ; les **textes par défaut du rappel** (objet et corps) sont documentés à l'écran tant qu'aucun texte
n'est saisi ; libellés fr/en, champs libellés pour les lecteurs d'écran.

**Limites** (registre §195) : durées calendaires uniquement — pas de jours ouvrables ni de fuseau propre au parcours
(l'échéance calculée de la plateforme, §115, reste le mécanisme adapté) ; un seul rappel, sans répétition ; pas
d'échéance calculée ni de report dynamique dans le parcours ; après la fin du processus, la trace d'un rappel en
échec ne survit que dans l'historique et les journaux du moteur (le job est supprimé avec l'instance).

Tests de référence : `ParcoursCompilerTest` (paramètres acceptés et refusés, durées, ordre rappel/expiration,
identifiants sans collision, XML d'avant figé octet pour octet, avertissement de variable jamais posée, sorties
normales vs expiration, textes par défaut du rappel, aucun test ignoré), `ParcoursTimerProcessIT` (vrai moteur :
rappel non interrompant, expiration interrompante avec saut asynchrone, échec aval = incident relançable qui ne
rouvre jamais la tâche, clôture du dossier quand la cible est `end`, textes par défaut du rappel et non les variables
de processus, tâche traitée avant l'échéance, échec d'envoi visible et non bloquant avec un seul e-mail par retente,
nouvelle version sans effet sur les instances en cours), `ParcoursTimerPortalIT` (portail activé : lien révoqué,
réponse tardive refusée, révocation et refus tenant malgré un échec aval, réponse en course avec l'expiration
refusée), `ParcoursConnectorProcessIT` (expiration vers un appel : un seul `POST` malgré un échec aval),
`SendNotificationUseCaseImplTest` (le canal EMAIL ne snapshotte ni `userId` ni `payload`), `ParcoursView.spec.ts`
(bloc replié, durée nombre + unité avec repli ISO, enregistrement exact des paramètres, suppression de la cible
d'expiration, avertissement durée sans cible, textes par défaut documentés à l'écran).
