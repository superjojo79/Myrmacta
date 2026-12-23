# §178 — Chiffres et filtres de liste d'une interface applicative

> **Statut :** ouvert · point de premier niveau · [registre](README.md)

**Décision (2026-12-22, l'auteur).** La façade `/app/<id>/api/…` de [§171](171-api-de-lecture-d-une-interface-applicative.md) calcule les
indicateurs et les graphiques d'une interface : `GET aggregates?type=…&aggregate=count|sum`, avec `field` (le champ sommé), `groupBy`,
`anyStatus`, `mine` et les filtres `f.<champ>` de la liste. Réponse : `total` et `groups` (`key`, `value` ; `""` : sans valeur).

- **Aucun droit nouveau.** Le chiffre porte sur les dossiers d'un type déclaré par l'interface, avec le droit de lecture par type de
  `/api/dossiers` : sans ce droit, un total nul, avant tout contrôle des champs (rien n'est révélé du schéma). Myrmacta n'a pas de droit
  par dossier : un chiffre ne dit rien que la liste du même type ne dise déjà.
- **Jamais un champ sensible**, ni en regroupement, ni en somme, ni en filtre, quel que soit le rôle. Regroupement sur un champ
  `SELECT`, `BOOLEAN` ou `DATE` seulement ; somme sur un champ `NUMBER` seulement ; 1 000 groupes au plus, au-delà la demande est
  refusée plutôt que tronquée. Calcul en base (jsonb), à la demande, sans stockage.
- **Filtres communs à la liste et aux chiffres** (la liste les ignorait) : `anyStatus` (20 au plus) retient le statut du dossier ou celui
  de son **dernier** processus ; `mine=true` retient les dossiers créés par l'utilisateur ou dont une tâche active lui est assignée
  (500 tâches assignées au plus, au-delà la demande est refusée).
- **Limites connues.** Un champ filtré doit être déclaré `searchable` ; sous PostgreSQL seulement pour les champs, comme la recherche.
  Le tri des listes et le filtre « contient » : [§185](185-tri-et-contient-des-listes-d-une-interface-applicative.md).
