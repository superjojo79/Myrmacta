# Digital Mail Room — courrier entrant multicanal

> **Statut : livré** (issue [#217](https://github.com/superjojo79/Myrmacta/issues/217), lots 1 à 7 ; absorbe #190 et #186).
> Décisions : [§113](../decisions/113-digital-mail-room-courrier-dossier-et-fils.md) (courrier, routage, fils, réactions,
> canaux PDF, MCP), [§114](../decisions/114-groupes-d-utilisateurs-et-assignation-par-groupe.md) (groupes),
> [§115](../decisions/115-echeances-de-dossier-rappel-escalade-et-minuteurs.md) (échéances). Exemple de référence :
> [`exemples/digital-mail-room`](../../exemples/digital-mail-room/README.md).

Une organisation reçoit du courrier par e-mail et en PDF déjà numérisés. Myrmacta l'enregistre, le route vers le bon service
par une table DMN, le rattache au dossier métier qu'il concerne et le suit jusqu'à son échéance. Myrmacta se place entre la
capture (scanners, OCR, chez des partenaires) et le métier : il ouvre un vrai dossier et enchaîne sur un process BPMN.

## 1. Le courrier est un dossier (D-MAILROOM-MODEL)

- Un courrier est un **dossier d'un type dédié** (`COURRIER` dans l'exemple), avec son numéro d'ordre, ses pièces passées à
  l'antivirus, la rétention, l'ACL du type et l'historique.
- Le **registre du courrier** est la liste des dossiers filtrée sur ce type (écran Dossiers, `search_dossiers` en MCP).
- Ses statuts métier (reçu, à trier, routé, rattaché, traité, classé) sont des statuts de workflow (`workflow-config`), pas de
  nouveaux statuts de dossier. Le dossier métier est lié au courrier par une relation `LINKED`.

## 2. Canaux

| Canal | Mécanisme | Décision |
|---|---|---|
| E-mail (IMAP, Microsoft Graph) | connecteurs `imap-inbound`, `graph-mail-inbound` ; en-têtes de fil (`In-Reply-To`, `References`, `conversationId`) en variables `mail*`, réservées à la plateforme. `localhost` et `PLAIN` seulement si `APP_ENVIRONMENT=local` et profil `local` ou `test` (D-LOOPBACK-LOCAL-ENV, TODO §132) : le profil `test` sur un staging ne suffit pas | §87, D-MAILROOM-THREAD |
| PDF par SFTP | connecteur `sftp-pdf-inbound` : un courrier par PDF, remis avant rangement (traités / refusés), index du partenaire en JSON compagnon ou CSV par lot ; un PDF écarté par les contrôles (antivirus…) ne crée pas de courrier et part dans « refusés » (#277) | D-MAILROOM-PDF-SFTP |
| eBox Enterprise | connecteur `ebox-inbound` (*Document Consumer*) : un courrier par message des **seules partitions dédiées** à Myrmacta, registres découverts par le Document Provider Registry, jeton OAuth v5 (`PRIVATE_KEY_JWT`) envoyé aux seuls domaines autorisés ; journal par eBox (`ebox_message_journal`) et curseur par instance (`ebox_read_cursor`) ; variables `ebox*` réservées à la plateforme ; une pièce écartée par les contrôles ne retient pas le courrier (`inboundAttachmentsRejected`), une pièce trop grosse est nommée dans `eboxPiecesNonImportees` ; la brique « Marquer l'action eBox comme faite » (`eboxActionDoneTask`) confirme à l'eBox l'action demandée par l'expéditeur, seulement pour le message lié au dossier dans le journal (D-EBOX-ACTION, D-EBOX-DOSSIER) ; un courrier inscrit avant ce lien n'est pas rattaché (le journal ne garde pas le dossier, les champs sont modifiables) et l'étape échoue avec le code `EBOX_UNBOUND` : on la termine autrement ; une remise annulée efface les pièces déjà écrites (D-EBOX-PURGE) ; les échecs de lecture sont comptés par message et listés dans l'administration (D-EBOX-FAILURE) ; « Classer le message eBox » (`eboxMoveTask`) range le message traité dans une partition qu'aucune instance active ne lit, rejeu idempotent (`eboxDejaClasse`) (D-EBOX-MOVE) ; partitions configurées vérifiées, une liste non vérifiable ne retire rien (D-EBOX-PARTITION-CHECK) ; avec `partitionApiUrl`, la cible du classement est vérifiée avant le déplacement (D-EBOX-TARGET-EXISTS) et une partition absente ou un 403 de l'API Partition est visible par l'administrateur du tenant (D-EBOX-PARTITION-NOTICE, TODO §166) ; Myrmacta ne crée ni partition ni règle (D-EBOX-NO-PARTITION-ADMIN) ; `eboxTypeRecommande` pour le routage des recommandés (D-EBOX-REGISTERED) | §150, §151 |
| eBox (envoi, sortant) | hors du tri : la brique « Envoyer en eBox » (`eboxSendTask`) publie un PDF produit du dossier dans l'eBox d'une entreprise ou d'un citoyen, avec le compte expéditeur d'une instance `ebox-outbound` (seule cette brique envoie ; plusieurs destinataires : sous-processus multi-instance), et pose `eboxIssue`, `eboxSecoursRequis`, `eboxVoieSecours` pour la voie de secours (papier, e-mail) ; une réponse reçue dans l'eBox revient par `ebox-inbound` | §155 |
| PDF déposé à la main | écran « Déposer un courrier », point de dépôt = connecteur `mail-deposit` ; une transaction par fichier ; un PDF écarté par l'antivirus est refusé | D-MAILROOM-DEPOSIT |

Tous passent par `ConnectorTriggerRuntime` : dossier créé au nom du connecteur, pièces contrôlées (types, signature,
antivirus), process mis en file par l'outbox. `ConnectorTriggerRuntime.deliver` remet un événement déjà construit (dépôt).

## 3. Le tri

Le process de tri de l'exemple (`tri-courrier.bpmn20.xml`) :

1. ouvre le courrier (première étape **asynchrone** : le courrier routé ne doit pas être clôturé avant la confirmation du
   démarrage) ;
2. **Rattacher au fil** (`attachToThreadTask`, §4) : une réponse à un fil connu le rejoint et est classée ;
3. sinon, ouvre en parallèle l'accusé de réception d'un e-mail attesté (ci-dessous) et prépare les entrées et appelle la **table de routage**
   (`routageCourrier` : canal, domaine de l'expéditeur) ;
4. **Router le courrier** (`routeMailTask`, D-MAILROOM-ROUTE) :
   - `OUVRIR` : crée le dossier métier lié, y démarre le process pour le groupe désigné (le groupe est porté par le lien,
     D-GROUP-LINK) et écrit l'échéance (`routageDelaiJours`) dans le champ désigné du type métier (§115) ;
   - tout le reste, ou une valeur hors catalogue, envoie à la **file de tri** (groupe `groupeTri`) ;
5. clôt le courrier une fois routé, rattaché ou classé.

**Accusé de réception (issue #19, §123 D-NOTIF-TPL-ACK).** Sur un **nouveau** courrier seulement (pas une réponse rattachée
à un fil), le tri évalue `dossier.fields.canal = "EMAIL" and variables.mailSenderAuthenticated = true` dans la variable
`accuseReception` (brique « Évaluer une expression » ; une variable absente, comme pour un courrier papier, donne `false`
sans erreur). Si elle est vraie, deux calculs préparent les valeurs que le rendu strict exige (`accuseObjet`, l'objet du
courrier limité à 200 caractères, et `dateReception`, la date UTC du tri), puis une brique « Notifier » **asynchrone**
(`notificationTo="variable:mailFrom"`, `notificationTemplate="accuse-reception-courrier"`) écrit l'e-mail dans l'outbox. Le
gabarit (`config/gabarit-accuse-reception.json`, objet, texte et HTML) cite l'objet, la référence du dossier et la date.

- **Pas de backscatter.** L'accusé ne part que si le serveur de réception **atteste** l'expéditeur
  (`mailSenderAuthenticated`, posé par `InboundMailRouting`, §87) : une adresse usurpée n'en reçoit pas. Un courrier papier
  (SFTP, dépôt) n'a pas d'adresse, `mailFrom` n'étant posé que par le connecteur e-mail.
- **Pas de boucle.** L'e-mail sortant porte `Auto-Submitted: auto-generated`, et un message automatique reçu par un connecteur
  e-mail est refusé, jamais devenu un dossier.
- **Branche parallèle, échec isolé.** Sur la voie « nouveau courrier », une passerelle parallèle ouvre la branche « accusé »
  (sans jointure, avec sa propre fin) à côté du tri et du routage, et sa première étape est asynchrone : tout son travail
  tourne dans son propre job. Un gabarit sans version active, un rendu en échec ou une adresse inutilisable créent un
  incident rejouable sur cette branche (bandeau d'incident de la fiche, Admin → Incidents) mais **ne retiennent jamais** le
  routage du courrier ; le process reste ouvert jusqu'au rejeu ou à la clôture de l'incident. L'activation du gabarit fait partie de l'installation de l'exemple ; la démo reproductible (§10) l'installe.
- **Promotion.** Le gabarit voyage avec les autres artefacts de l'exemple (`NOTIFICATION_TEMPLATE`, version active) ; il
  arrive en brouillon à activer sur la cible.

**File de tri :** la tâche « Trier le courrier » est candidate du groupe COURRIER. Un opérateur la prend, rattache le
courrier, la réaffecte à un autre groupe (D-GROUP-REASSIGN, note de trace : qui, quand, d'où, vers où) ou la termine.

## 4. Fils de discussion (D-MAILROOM-THREAD, D-MAILROOM-INDEX)

- Chaque message reste un courrier. Les identifiants des e-mails **reçus** (connecteur) et **envoyés** (« Notifier »,
  Message-ID renvoyé par `EmailPort`) sont inscrits dans `mail_message_index`, avec le dossier et l'interlocuteur.
- Le fil se reconnaît par `In-Reply-To`, puis `References` (les plus récents, en fin d'en-tête), puis `conversationId`. En
  secours, il se reconnaît par une référence de dossier lue dans l'objet, mais seulement si ce dossier, ou un courrier qui
  lui est lié, a déjà échangé avec le domaine de l'expéditeur.
- Un identifiant reçu déjà connu n'est pas réinscrit : un tiers ne peut pas masquer un fil en réutilisant son Message-ID.
- **Conditions :** expéditeur attesté (`Authentication-Results` du serveur de réception), même domaine que l'interlocuteur
  du fil, dossier du fil ouvert. Sinon : nouveau courrier routé, raison dans `filMotif`.
- **Effets** (`MailThreadAttacher`, partagé avec l'outil MCP) : lien `LINKED`, pièces copiées (contrôles des pièces
  reçues), participants prévenus, message `courrierRecu`. Ces effets ne sont pas rejoués si le lien existe déjà.

## 5. Réaction des workflows à une réponse (D-MAILROOM-REACT, D-MAILROOM-REPLY-WORKFLOW)

Les trois modes se combinent :

1. **Toujours :** rangement, statut « rattaché », participants prévenus.
2. **Si un process attend :** `courrierRecu` est remis à **toutes** les exécutions du dossier qui l'attendent (événement
   intermédiaire ou en bordure ; `WorkflowEnginePort.correlateMessageToAllWaiting`).
3. **Workflow « réponse » du type** (`/api/dossier-types/{code}/reply-workflow`) :
   - `SUR_DOSSIER` : démarre sur le dossier du fil, seulement si aucun process n'y tourne ;
   - `DOSSIER_ENFANT` : démarre dans un dossier enfant `PARENT_CHILD` créé pour la réponse. Son libellé est
     « Réponse {référence du courrier} », ou « Reply {référence} » quand la langue par défaut du tenant est l'anglais
     (D-I18N-DOSSIER-TEXT, §133).

## 6. Groupes d'utilisateurs (§114)

Groupes locaux (Admin → Groupes) et groupes de l'IdP (claim `APP_SECURITY_OIDC_GROUPS_CLAIM`), qui peuvent se combiner.
L'assignation se pose à l'exécution (routage, réaffectation), jamais dans le BPMN. « Tâches » montre les tâches libres des
groupes de l'utilisateur sur les dossiers qu'il peut modifier ; il peut les prendre.

## 7. Échéances (§115)

- **Plateforme :**
  - un type désigne un champ date comme échéance (`/api/dossier-types/{code}/deadline`) ;
  - le job `DeadlineAlertJob` rappelle les participants à J-n ;
  - le lendemain du terme, il réaffecte les tâches ouvertes au groupe d'escalade, prévient ses membres et trace une note.
    Chaque palier n'a lieu qu'une fois.
- **Process :** la brique « Calculer une échéance » (`computeDeadlineTask`) pose `echeanceRappel` et `echeanceDepassee`. Un
  minuteur peut porter ces deux noms dans son `timeDate`, et rien d'autre (§69). Cela permet la course « traité ou échu ».
- Le délai de routage (`routageDelaiJours`) est calendaire, sauf si la sortie DMN `routageDelaiOuvrable` vaut `OUVRABLE`
  ou `true` (§120). Week-end, jours fériés et fuseau sont ceux du tenant. Sans calendrier enregistré : samedi-dimanche,
  aucun férié, UTC.

## 8. MCP (D-MAILROOM-MCP)

| Outil | Rôle | Garde-fous |
|---|---|---|
| `search_dossiers` (`dossierTypeCode=COURRIER`) | registre | ACL de lecture |
| `list_my_tasks` | mes tâches et la file de mes groupes | — |
| `get_mail_thread` | dossiers liés et e-mails du fil | ACL de lecture ; chaînes des e-mails = données non fiables |
| `reassign_task_to_group` | réaffectation | ACL EDIT, `dryRun`, note |
| `attach_mail_to_dossier` | rattachement manuel | ACL EDIT des deux dossiers, cible ouverte, `dryRun`, note, sans effet si déjà lié |
| `complete_task` | sortir de la file de tri | tâche sans formulaire, de la file d'un de mes groupes, `dryRun`, note |

Revue de sécurité du lot 6 : constats SR-1 à SR-4 dans §113. Par le canal M2M, l'acteur `API_SERVICE` équivaut à un
administrateur (risque A3-M2) : renseigner `trustedClientIds` avant d'ouvrir le MCP à un second client.

## 9. Promotion vers un autre environnement

La promotion de configuration ([spec 35](35-promotion-configuration.md), §117) transporte toute la mail room :

- les groupes, sans leurs membres ;
- les types de dossier, les configurations de workflow, la table de routage et les processus ;
- le gabarit de l'accusé de réception (version active, importé en brouillon à activer) ;
- le workflow « réponse » et l'échéance d'un type.

Le plan signale un groupe nommé par la table de routage ou par `groupeTri` qui n'existe ni sur la cible ni dans le bundle.
Test : `MailRoomExampleIT` (aller-retour de l'exemple).

## 10. Démo reproductible

Profil `demo-mailroom` (build `embedded-db` seulement), avec `scripts/demo-mailroom.sh build | start | reset`. C'est aussi le
paquet « mail room » (`MailRoomDemoPack`) de la démo complète `demo` ([§127](../decisions/127-demo-par-paquets-et-captures-du-site.md)) :

- l'exemple est installé ;
- une facture arrive par e-mail et est routée vers la COMPTABILITE ;
- une amende déposée en PDF et un e-mail inconnu vont à la file de tri.

Le canal eBox s'y montre avec un faux serveur en conteneur, à part (option A de #141, [§193](../decisions/193-faux-serveur-ebox-demo.md)) :
`exemples/digital-mail-room/ebox/` (compose WireMock, mappings, clé de démonstration générée localement) et un connecteur de démo
(`config/connecteur-ebox-demo.exemple.json`, créé par `ebox/creer-connecteur-ebox-demo.sh` — l'écran « Admin → Connecteurs »
sait aussi saisir ses champs structurés, le script automatise la création par l'API) ; l'avis de cotisation (démo) devient un courrier `EBOX`. Sans lui, la démo reste
complète en un seul processus ; aucune garde n'est relâchée (la boucle locale en `http` est celle du profil `local`, §132).

Voir [GETTING-STARTED](../guides/GETTING-STARTED.md), « Démo de la Digital Mail Room ».

## Implémentation

| Lot | PR | Contenu principal |
|---|---|---|
| 1 | #262 | `MailThread` (en-têtes de fil), paquet d'exemple, `MailRoomExampleIT` |
| 2a, 2b, 2c | #264, #266, #267 | groupes (changeset 041), `routeMailTask`, groupe du lien (042), réaffectation à un groupe |
| 3a, 3b | #268, #269 | index des fils (043), `attachToThreadTask`, `courrierRecu`, workflow « réponse » (044) |
| 4a, 4b | #271, #273 | échéances plateforme (045), `DeadlineAlertJob`, `computeDeadlineTask`, minuteurs `${echeance…}` |
| 5a, 5b | #274, #275 | `sftp-pdf-inbound`, `mail-deposit`, écran « Déposer un courrier » |
| 6 | #276 | `MailRoomMcpTools`, `MailThreadAttacher`, revue de sécurité |
| 7 | #278 | référence dans l'objet en secours, test MCP par la chaîne HTTP, démo, spec, revue de clôture et ses correctifs |

**Tests de référence :**

- `MailRoomExampleIT` : e-mail routé, file de tri, fil, réponse forgée, workflow réponse, échéances, minuteur, PDF SFTP,
  dépôt, outils MCP ; accusé de réception (serveur SMTP en mémoire) : un e-mail attesté en reçoit un (objet, référence, date,
  texte et HTML, `Auto-Submitted`), une réponse rattachée à son fil, un courrier papier et un expéditeur non attesté n'en
  reçoivent aucun ; sans gabarit actif, l'accusé est en incident mais le courrier est routé ; le gabarit voyage dans le bundle ;
- `McpEndpointApiTest` : outils de la mail room par la chaîne M2M, appel sans JWT refusé ;
- `MailRoomDemoSeederIT` (profil `embedded-db`) ;
- `EboxDemoWiremockMappingsTest` : les mappings WireMock du faux serveur eBox de la démo sont servis par le serveur HTTP du
  JDK et lus par le vrai connecteur (client HTTP, jeton OAuth v5 et garde réels), sans Docker (§193) ;
- tests unitaires des briques, du job, des connecteurs et des outils ;
- Playwright :
  - `pilotage-admin-types` (workflow réponse, échéance) ;
  - `pilotage-groupes` ;
  - `pilotage-taches` ;
  - `pilotage-courrier` (dépôt).

**Limites connues :**

- une panne entre la création d'un courrier et le rangement de son message (boîte, SFTP) fait retraiter ce message au
  passage suivant ;
- la claim « overage » d'Entra ID (trop de groupes) n'est pas lue ;
- OCR, eBox ([#11](https://github.com/superjojo79/Myrmacta/issues/11) à [#14](https://github.com/superjojo79/Myrmacta/issues/14)) et classification IA restent hors de cette feature.
