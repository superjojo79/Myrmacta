# §158 — Contrats de requête et de réponse pour http-rest (JSON Schema, OpenAPI)

> **Statut :** ouvert · point de premier niveau · [registre](README.md)

[ ] ouvert (2026-12-04, cadrage ; issue à créer). Document de travail : `docs/ai/2026-12-04-http-rest-contrats-schema-openapi.md`.
Prolonge [§48](048-activation-du-connecteur-http-rest-en-role.md), [§78](078-mapping-d-une-reponse-de-connecteur-champs.md),
[§112](112-orchestration-technique-requete-construite-par-le-bpmn.md) et [§157](157-http-rest-authentification-basic-et-en-tetes-d-instance.md).

**Constat.** `http-rest` n'a aucun contrat : la requête est une expression JSONata (`flowable:connectorRequest`) vérifiée pour sa seule
syntaxe, la réponse est `{status, body}` avec `connectorResult.json` et `fieldMappingTask` (§78) qui contrôle le type à l'écriture dans le
champ du dossier. Rien ne décrit ce que le service attend ni ce qu'il renvoie : pas de catalogue d'opérations, pas de validation avant
l'envoi, pas d'aide à la conception.

**Direction proposée (non tranchée).** Un catalogue d'opérations par instance, exprimé en JSON Schema, saisi à la main ou importé
depuis un document OpenAPI figé à l'enregistrement (les `servers`, `securitySchemes` et `$ref` distants sont ignorés ou refusés), choisi dans
le BPMN par un attribut littéral `flowable:connectorOperation`. Additif : sans contrat, rien ne change.

**Tranché le 2026-12-04.** Modèle O3 (Q1), requête stricte et réponse en alerte (Q3), validateur tiers et lecteur OpenAPI maison (Q4). Les autres questions
sont des hypothèses nommées dans le document de travail.
