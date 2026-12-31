# §199 — Notifications : variables lues selon le canal

> **Statut :** clos · point de premier niveau · [registre](README.md)

[x] clos (2026-12-30, issue [#334](https://github.com/superjojo79/Myrmacta/issues/334)).

**Constat.** La brique « Notifier » résolvait `notificationWebhookConfigId` et `notificationPayload` quel que soit le canal demandé. Une variable sans rapport avec l'envoi, mais laissée dans le processus avec une valeur mal formée, faisait donc échouer l'étape : un UUID invalide pour un envoi `EMAIL`, ou un payload qui n'est pas une `Map` pour `EMAIL`. L'erreur ne désignait aucune donnée réellement consommée par le canal demandé.

**D-NOTIF-CHANNEL-VARIABLES.** `notificationWebhookConfigId` n'est lu que si le canal `WEBHOOK` est demandé. `notificationPayload` n'est lu que pour `WEBHOOK` ou `BROWSER`. Pour `EMAIL` seul, ces deux variables sont ignorées, sans même être lues dans l'exécution. Rien ne change pour les processus existants bien formés : lorsqu'un canal consomme une variable, son contrat et ses erreurs restent ceux d'avant — `notificationWebhookConfigId` doit être un UUID valide pour `WEBHOOK`, et une valeur non nulle de `notificationPayload` doit être une `Map` pour `WEBHOOK` ou `BROWSER` ; une valeur absente donne toujours un payload vide. `BROWSER` ignore un `notificationWebhookConfigId` mal formé, tandis que `WEBHOOK` continue de le refuser.

**Impacte :** `NotificationDispatchTask`, `NotificationDispatchTaskTest`, `BlockAttributesDelegatesTest`, `docs/specs/09-notifications.md`, `docs/guides/GUIDE-CONCEPTION-BPMN.md`, [identifiants.md](identifiants.md).

**Tests.** `NotificationDispatchTaskTest` couvre l'ignorance des deux variables mal formées pour `EMAIL`, l'ignorance de l'UUID webhook pour `BROWSER`, le maintien du payload pour `BROWSER`, et les erreurs conservées pour les canaux qui consomment ces variables. `BlockAttributesDelegatesTest` vérifie la lecture des paramètres portés par le BPMN lorsque `WEBHOOK` est demandé.
