# §186 — Déclencheurs transactionnels : un événement est pris en charge entièrement, ou pas du tout

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Contexte (2026-12-23).** Le [§16](016-outbox-transactionnel-et-connectortriggerruntime-option-b.md) annonce une
transaction unique côté producteur. Seul le chemin Kafka ([§184](184-declenchement-des-connecteurs-et-messages-kafka.md))
et quelques appelants la posaient. Défaut reproduit par `ConnectorTriggerTransactionIT` : une erreur après la création du
dossier laissait un dossier sans workflow (webhook, `scheduler`).

**Décision (`D-TRIGGER-TX`).**

- `ConnectorTriggerRuntime` traite **chaque événement** dans une transaction (dossier, index des courriers, pièces, outbox).
  Elle couvre `scheduler`, `batch-import` (ligne par ligne) et les connecteurs à interrogation (message par message).
- Une transaction déjà ouverte par l'appelant est **rejointe sans être marquée** : une erreur que l'appelant attrape ne
  l'annule pas.
- **Webhook** : une transaction pour **la requête entière**. Une requête à plusieurs éléments qui échoue ne laisse rien, et
  la nouvelle tentative de l'émetteur ne crée pas de doublon.
- **Signal Flowable** : inchangé. Il s'exécute dans la transaction du process émetteur. Une erreur d'écriture en base
  annule donc aussi l'étape émettrice (rien n'est perdu) ; un déclencheur mal configuré est journalisé sans la bloquer.

**Écarté.** Isoler le signal après la validation de la transaction émettrice : une panne passagère perdrait alors le
déclenchement, avec pour seule trace un avertissement.

**Conséquences.**

- Le compteur de références du type de dossier reste verrouillé jusqu'à la fin de la transaction, stockage et antivirus des
  pièces compris : les créations simultanées du même type attendent.
- Boîtes IMAP et Graph : une panne de la base pendant l'ajout d'une pièce annule tout le courrier (rangé parmi les
  refusés), au lieu de créer un dossier amputé de la pièce. Une panne du stockage reste signalée sur le dossier créé.
- Un webhook à très nombreux éléments tient une seule transaction longue (bornée par la taille maximale du corps).

**Impacte :** `domain/connector/usecase/ConnectorTriggerRuntimeImpl`, `infrastructure/config/ConnectorConfig`,
`infrastructure/web/connector/WebhookController`, [06-connecteurs.md](../specs/06-connecteurs.md).
