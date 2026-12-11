# §166 — eBox : partition cible vérifiée, signalement à l'administrateur

> **Statut :** clos · point de premier niveau · [registre](README.md)

[x] clos (2026-12-08, issue [#145](https://github.com/superjojo79/Myrmacta/issues/145)). Suite de
[§151](151-ebox-partitions-classement-recommandes.md). Comportement : [spec 06](../specs/06-connecteurs.md) §
« Implémentation — partitions eBox visibles » et [spec 49](../specs/49-digital-mail-room.md) § « Canaux ».

**Constat.** La revue de clôture du lot 2 (§151) laissait trois points bas. Le guide de conception dit que la partition
cible de « Classer le message eBox » doit exister, mais `changePartition` partait sans le vérifier. Une partition
configurée absente, et un 403 durable de l'API Partition (scope manquant), n'existaient que comme un `warn` répété à
chaque passage dans le journal du serveur : l'administrateur du tenant ne les voyait pas. Aucun test d'intégration ne
déployait ni n'exécutait la brique `eboxMoveTask`.

**Décisions.**

- **D-EBOX-TARGET-EXISTS.** Quand `partitionApiUrl` est renseignée, `moveToPartition` lit la liste des partitions (mêmes
  règles que D-EBOX-PARTITION-CHECK) avant `POST /ebox/messages/changePartition`. Si la liste est vérifiable et que la
  cible en est absente, l'étape échoue avec un message qui dit de la créer sur le portail, et l'appel n'a pas lieu. Si
  l'API répond 403, l'étape échoue aussi : le contrôle demandé n'a pas pu avoir lieu, et le constat `FORBIDDEN` est
  inscrit (D-EBOX-PARTITION-NOTICE). Exception de rejeu (D-EBOX-MOVE) : si le message est déjà dans la cible, l'étape
  passe avec `eboxDejaClasse`, sans `changePartition`, même quand ce contrôle échoue. Une liste non vérifiable (autre
  erreur, liste vide ou incomplète) ne bloque pas le déplacement : l'eBox répond elle-même, comme aujourd'hui pour la
  lecture. Sans `partitionApiUrl`, rien ne change.
- **D-EBOX-PARTITION-NOTICE.** Le constat du contrôle est une ligne par instance (`ebox_partition_notice`, changeset 058) :
  `MISSING` et les identifiants absents, ou `FORBIDDEN` et un détail vide. Elle est commise à part du passage, réécrite
  seulement quand le constat change, effacée quand le contrôle réussit ou que l'URL est retirée. Une liste non
  vérifiable ne l'efface pas et ne la remplace pas. `GET /api/connectors` (liste et fiche, `TENANT_ADMIN`) la renvoie
  dans `partitionCheck` quand elle existe ; l'écran Admin → Connecteurs l'affiche. Le `warn` de partition absente ou de
  403 n'est émis qu'au changement du constat.

**Hors périmètre.** Création des partitions (D-EBOX-NO-PARTITION-ADMIN). Les constats de [#140](https://github.com/superjojo79/Myrmacta/issues/140)
(champs modifiables, fichiers orphelins, message qui échoue toujours) ne sont pas traités ici.

**Impacte.** `docs/specs/06-connecteurs.md`, `docs/specs/49-digital-mail-room.md`, `docs/guides/GUIDE-CONCEPTION-BPMN.md`,
`docs/guides/GUIDE-UTILISATEUR.md`.
