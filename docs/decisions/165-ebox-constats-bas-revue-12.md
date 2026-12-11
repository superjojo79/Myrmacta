# §165 — eBox : constats bas de la revue de clôture de #12

> **Statut :** clos · point de premier niveau · [registre](README.md)

[x] clos (2026-12-08, issue [#140](https://github.com/superjojo79/Myrmacta/issues/140)). Suite de §150. Comportement :
[spec 49](../specs/49-digital-mail-room.md) § « Canaux », [spec 06](../specs/06-connecteurs.md),
[guide de conception BPMN](../guides/GUIDE-CONCEPTION-BPMN.md), [guide utilisateur](../guides/GUIDE-UTILISATEUR.md).

**Constat.** La revue de clôture de #12 a laissé quatre points de sévérité basse. Un gestionnaire peut modifier
`eboxRegistre` et `eboxMessageId` et faire confirmer ou classer un autre message déjà lu par ce tenant dans la même
eBox. Une course entre deux instances, ou une exception après l'écriture des pièces, laisse des fichiers dans le
stockage alors que la base est annulée. La lecture bornée à 90 jours ne signale un message qui échoue toujours que
par un avertissement de log. Quatre cas de la lecture n'avaient pas de test.

**Décisions.**

- **D-EBOX-DOSSIER** (choix le plus sûr, 2026-12-08). Le message pris en charge est lié au dossier de courrier dans
  `ebox_message_journal.dossier_id` et dans `ebox_dossier_binding`, dans la même transaction que la remise. Le routage
  recopie ce lien vers le dossier métier (`copyBinding`), sans lire les champs. Les briques eBox et les opérations de
  service n'agissent que si le dossier du process est lié à exactement ce message, pour l'eBox de l'instance. Les
  variables et les champs ne font plus foi : les modifier ne change pas la cible. Écarté : rendre les champs non
  modifiables (`managedByWorkflow`). Le routage n'a pas le droit de les écrire (D-MANAGED-WRITE), or le process métier
  ne reçoit aucune variable. Le journal d'avant ce lien ne contient pas le dossier, et les champs `eboxRegistre` /
  `eboxMessageId` sont modifiables : aucun rattrapage. Confirmer ou classer un tel dossier échoue avec le code
  `EBOX_UNBOUND` ; le message d'incident dit de terminer l'étape autrement.
- **D-EBOX-PURGE.** Les références des pièces écrites pendant la remise sont connues de l'appelant. Si `recordTaken`
  rend faux ou si la transaction est annulée, le connecteur les efface. Le stockage enregistre en plus un rappel
  exécuté au rollback, pour une exception survenue après l'écriture et avant le retour de la remise. La suppression
  est idempotente. Une course n'est pas comptée comme un échec du message : l'autre instance l'a pris.
- **D-EBOX-FAILURE.** Chaque échec de prise en charge (pièce en HTTP 403, exception de remise) incrémente un compteur
  par instance, registre et message (`ebox_message_failure`). Le motif stocké est un code d'au plus 40 caractères
  (`HTTP_403`, nom de classe), jamais le corps du message ni le texte de l'exception. L'administration
  (`GET /api/connectors/{id}/ebox-failures`, `TENANT_ADMIN`) liste au plus 50 lignes. Le compteur est effacé quand le
  message est pris en charge. Une autre instance ou un autre type de connecteur ne rend pas cette liste.

**Hors périmètre.** Le même orphelin existe pour le SFTP quand une pièce est refusée : le rappel au rollback du
stockage le couvre pour toute écriture faite dans une transaction, sans traitement propre au connecteur SFTP.

**Impacte.** `docs/specs/49-digital-mail-room.md`, `docs/specs/06-connecteurs.md`,
`docs/guides/GUIDE-CONCEPTION-BPMN.md`, `docs/guides/GUIDE-UTILISATEUR.md`, `docs/decisions/identifiants.md`.
