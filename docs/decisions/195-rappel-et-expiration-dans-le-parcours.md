# §195 — Rappel et expiration dans le parcours

> **Statut :** clos · point de premier niveau · [registre](README.md)

[x] clos (2026-12-30, issue [#315](https://github.com/superjojo79/Myrmacta/issues/315), lot 2 : rappel et expiration
sur une tâche — sur les étapes QUESTION et EXTERNAL du concepteur de parcours, §88 ; la conception imposait de
réutiliser l'existant sans nouveau delegate ni élargissement de liste blanche ou de scanner). Complété le même jour
après relecture du lot 2 : la suite de l'expiration part dans son propre job asynchrone (un échec aval ne l'annule
plus), le rappel sans objet ni corps part avec des textes littéraux par défaut, et une durée d'expiration sans cible
s'affiche comme avertissement à l'écran.

**Constat.** Le concepteur de parcours (§88) ne savait exprimer aucun minuteur : le GUIDE-UTILISATEUR renvoyait les
rappels et expirations vers l'éditeur BPMN, et le seul mécanisme comparable côté parcours était l'attente (`WAIT`,
durée ISO 8601 entre deux étapes) — rien sur la tâche elle-même.

**Décisions.**

- **D-PARCOURS-TIMERS.** Sur les étapes QUESTION et EXTERNAL seulement, paramètres facultatifs :
  - **Rappel** : `reminderAfter` (durée ISO 8601, même grammaire et même contrôle que `duration` du WAIT, y compris le
    message d'erreur), `reminderTo` (même grammaire de destinataire que `notificationTo` : adresse littérale,
    `dossierField:<nom>`, `variable:<nom>` — seule la grammaire des sources est contrôlée, jamais le format d'une
    adresse littérale), `reminderSubject`, `reminderBody`. Sans objet ni corps, le compilateur émet des **textes
    littéraux par défaut** — objet « Rappel : <libellé de l'étape> » (tronqué à la limite du champ), corps « Une
    réponse à l'étape « <libellé de l'étape> » est attendue. » : aucune variable de processus ne fournit l'objet, le
    corps, le `userId` ou le `payload` du rappel (relecture lot 2). Compile en un événement de bordure
    **non interrompant** (`cancelActivity="false"`, `timeDuration` littérale), suivi de la brique « Notifier »
    existante (delegate `notificationDispatchTask`, canaux `EMAIL` littéraux) puis d'une **fin propre** — la branche
    du rappel ne rejoint jamais le chemin principal. **Un seul** rappel, aucune répétition.
  - **Expiration** : `timeoutAfter` (durée ISO 8601) et `timeoutNext` (étape ou `end`), **toujours ensemble** (l'un
    sans l'autre est refusé, comme une cible inconnue ou qui boucle sur l'étape elle-même). Compile en un événement de
    bordure **interrompant** (`cancelActivity="true"`), suivi d'un **saut asynchrone** — `intermediateThrowEvent`
    `<etape>TimeoutThen` marqué `flowable:async="true"` — qui rejoint la cible (relecture lot 2) : l'interruption est
    validée dans la transaction du minuteur, la suite part dans son propre job. **Un échec en aval ne l'annule plus** :
    la tâche fermée ne réapparaît pas, l'échec devient un incident visible et relançable (`RETRYING` puis lettre
    morte `INCIDENT`, rejouable par l'API applicative) — un incident, pas une passerelle bloquée. Quand la cible est
    un appel CONNECTOR, la règle d'**une seule tentative** (§194) tient : un échec en aval ne rejoue jamais le `POST`.
    Quand un rappel existe aussi, sa durée doit **précéder**
    l'expiration (comparaison des durées quand elles sont comparables).
- **Graphe** : `timeoutNext` est une vraie arête — atteignabilité et « boucle sans issue » la parcourent — mais **une
  expiration ne suffit pas à elle seule à prouver que l'étape a une sortie normale** : l'issue sans sortie se juge
  sur les arêtes normales seules. Le compilateur **avertit** quand une décision joignable depuis la cible de
  l'expiration lit une variable produite uniquement par l'étape qui expire (sur ce chemin, elle n'est jamais posée —
  à l'exécution, l'aiguillage échoue et devient un incident relançable, pas un blocage silencieux).
- **Identifiants** : `<etape>Reminder`, `<etape>ReminderNotify`, `<etape>ReminderEnd`, `<etape>Timeout`,
  `<etape>TimeoutThen` — collisions refusées avec les identifiants d'étapes, les éléments du process et les clés de
  processus existantes.
- **Réutilisation de l'existant** : aucun nouveau delegate (la brique « Notifier » sert le rappel), aucun
  élargissement de liste blanche ni du scanner — la `timeDuration` **littérale** passe les contrôles existants,
  prouvé par un déploiement réel dans les tests d'intégration. Un parcours sans minuteurs compile **octet pour
  octet** comme avant (XML figé par test), et une nouvelle version compilée ne touche pas les instances en cours.
- **Échec d'envoi du rappel** (réserve arbitrée avant l'implémentation) : le déclenchement de la bordure et l'envoi
  forment **une seule transaction** — l'échec de l'envoi annule le déclenchement, le jeton du rappel ne s'installe
  jamais. Donc **pas de blocage** : la tâche principale reste traitable, le processus et le lien dossier/workflow se
  ferment, le workflow suivant peut démarrer. L'échec reste **visible** : job avec exception (état `RETRYING`),
  message réservé aux administrateurs dans l'interface d'incidents ; le moteur retente seul et chaque tentative
  n'envoie l'e-mail qu'**une fois** (une lettre morte resterait relançable à la main). Après la fin du processus, le
  job en échec est supprimé avec l'instance : la trace survit dans l'historique et les journaux du moteur, pas dans
  l'interface — garder une trace applicative demanderait une construction nouvelle (écartée ici).
- **Étape EXTERNAL** : l'expiration interrompt la tâche externe, ce qui **révoque le lien portail** (D-PORTAL-HOOK,
  raison `TASK_GONE`) ; la réponse tardive du tiers — consultation comme soumission — reçoit le refus neutre du
  portail (lien non actif, tâche disparue : double protection du `PortalAccessResolver`). La révocation et le refus
  tiennent même si la cible de l'expiration échoue ensuite, et une réponse qui arrive pendant que la cible
  « Notifier » de l'expiration s'exécute reste refusée : l'e-mail de l'expiration part exactement une fois.
- **Écran** : bloc replié « Rappel et expiration » sur QUESTION et EXTERNAL (ouvert quand un minuteur est réglé) ;
  durée en nombre + unité (minutes, heures, jours) avec repli ISO 8601 visible et modifiable (durées composites) ;
  destinataire du rappel dans les listes habituelles ; `timeoutNext` vidé comme un `defaultNext` quand sa cible est
  supprimée, et une durée d'expiration restée **sans cible** affiche sur l'étape l'avertissement « ce qui manque »
  au lieu d'un refus sans repère à l'enregistrement (relecture lot 2) ; les **textes par défaut du rappel** sont
  documentés à l'écran tant qu'aucun objet ni corps n'est saisi ; libellés fr/en et libellés accessibles.

**Limites.** Durées **calendaires** : ni jours ouvrables ni fuseau propre au parcours (l'échéance de la plateforme,
§115, avec son calendrier et ses rappels réglables, reste le mécanisme pour une échéance calculée). **Un seul**
rappel, sans répétition. Pas d'échéance calculée ni de report dynamique dans le parcours. Après la fin du
processus, un rappel en échec ne laisse aucune trace dans l'interface d'incidents (le job part avec l'instance ;
l'historique et les journaux du moteur les gardent). Le rappel et l'expiration d'une même étape vivent dans la
définition publiée : les modifier republie une nouvelle version, sans effet sur les instances en cours.

**Impacte :** `ParcoursCompiler` (paramètres, minuteurs, graphe, avertissements, identifiants), `ParcoursTools`
(description MCP `define_parcours`), `ParcoursStepsEditor.vue`, `DurationInput.vue` (nouveau), i18n fr/en ;
spec 44 (§13), GUIDE-UTILISATEUR (phrase de renvoi des minuteurs et bloc du §14, échéance du type toujours conseillée
pour les jours ouvrables), GUIDE-CONCEPTION-BPMN (portée de la règle « ni `timeDuration` » clarifiée : elle vise les
minuteurs d'échéance à date calculée, une `timeDuration` littérale reste admise), `identifiants.md`, registre §195.

**Tests.** `ParcoursCompilerTest` (paramètres acceptés et refusés, grammaire et contrôle des durées identiques au
WAIT, rappel avant expiration, `timeoutNext` existant et sans boucle, collisions d'identifiants refusées, XML
d'avant #315 lot 2 figé octet pour octet sur quatre parcours, avertissement de variable jamais posée après
expiration, l'expiration ne prouve pas une sortie normale, saut asynchrone `TimeoutThen` et cible CONNECTOR à une
seule tentative, textes par défaut du rappel, aucun test ignoré) ; `ParcoursTimerProcessIT` (vrai moteur, déploiement par
la vraie API et démarrage par le vrai chemin : rappel non interrompant avec un seul e-mail puis fin propre,
expiration interrompante vers sa cible avec son saut asynchrone, échec aval = incident visible puis relançable qui ne
rouvre jamais la tâche expirée, clôture du dossier quand la cible est `end` avec clôture demandée, rappel sans
textes = textes par défaut et non les variables de processus, tâche traitée avant l'échéance sans minuteur restant,
échec d'envoi visible
(RETRYING via la vraie interface d'incidents) puis retente qui envoie exactement un e-mail, échec d'envoi qui ne
bloque ni la fin du parcours ni la clôture du lien, nouvelle version déposée sans effet sur l'instance en cours) ;
`ParcoursTimerPortalIT` (portail activé, vrai moteur : l'expiration d'une étape EXTERNAL révoque le lien portail,
consultation et soumission tardives refusées, révocation et refus tenant malgré un échec aval, réponse en course
avec l'expiration refusée et e-mail parti une seule fois) ; `ParcoursConnectorProcessIT` (expiration vers un appel :
un seul `POST` malgré un échec aval, la question reste fermée) ; `SendNotificationUseCaseImplTest` (le canal EMAIL ne
snapshotte ni `userId` ni `payload`) ; `ParcoursView.spec.ts` (bloc replié et ouvert, durée nombre + unité
avec repli ISO visible et modifiable, valeur effacée disparaît du paramètre, enregistrement exact du rappel et de
l'expiration, suppression de la cible d'expiration, avertissement durée sans cible, textes par défaut documentés à
l'écran).
