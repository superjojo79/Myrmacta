# §184 — Déclenchement des connecteurs et messages Kafka en échec ; Spring Integration non retenu

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Contexte (2026-12-23).** Évaluation de Spring Integration demandée par l'auteur pour réduire le code spécifique des
connecteurs.

**Décision (l'auteur) : Spring Integration n'est pas adopté.** La plomberie remplaçable pèse moins de 1 % du code Java ;
eBox et Graph n'y ont aucun équivalent ; son SFTP repose sur Apache MINA et non sur SSHJ ; il ajouterait une seconde
orchestration à côté de BPMN et DMN. À revoir si plusieurs protocoles nouveaux deviennent nécessaires (un service
d'intégration externe serait alors préféré).

**Messages Kafka (défaut corrigé).** Toute erreur était attrapée dans le consommateur, donc l'offset validé : un message
arrivé pendant une indisponibilité de la base était perdu. Désormais (`D-KAFKA-REDELIVERY`) :

- un message est traité dans **une transaction** (dossier, index des courriers, outbox), pour qu'une nouvelle remise ne
  laisse pas de dossier en double ;
- **panne passagère** (exceptions de données transitoires, ressource indisponible, SQLSTATE 08, 40, 53, 57P) : l'exception
  remonte au conteneur, qui ne valide pas l'offset et remet le message avec une attente de 1 s à 30 s, **sans limite**
  (le gestionnaire par défaut de Spring Kafka abandonne après dix essais immédiats) ;
- **tout autre échec** : message journalisé puis ignoré, comme avant, pour ne pas bloquer la partition.

**Un seul job de déclenchement (`D-TRIGGER-JOB`).** `ConnectorTriggerJob` remplace les trois jobs `scheduler`,
`batch-import` et interrogation entrante, quasi identiques. Les propriétés de cadence et les règles ne changent pas
(créneau rendu en cas d'échec pour le cron, gardé pour l'interrogation). Seul écart : une instance `scheduler` à
l'expression cron illisible n'arrête plus les suivantes. Remplace `D-BATCH-CRON-JOB`.

**Limites connues.**

- Une panne passagère bloque la partition tant qu'elle dure ; le seul signe est un avertissement répété au journal.
- Remise « au moins une fois » : un arrêt entre l'écriture en base et la validation de l'offset peut créer un doublon.
- Un échec permanent reste sans trace autre que le journal (pas de file des lettres mortes).
- La transaction n'est posée que sur le chemin Kafka ; les autres déclencheurs (webhook, `scheduler`, signal Flowable)
  appellent encore le runtime sans transaction commune, contrairement à ce qu'annonce le [§16](016-outbox-transactionnel-et-connectortriggerruntime-option-b.md). À traiter à part.

**Impacte :** `infrastructure/connector/ConnectorTriggerJob`, `infrastructure/connector/kafka/**`,
[06-connecteurs.md](../specs/06-connecteurs.md), [36-verrou-jobs-planifies.md](../specs/36-verrou-jobs-planifies.md).
