# §185 — Tri et filtre « contient » des listes d'une interface applicative

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-23, l'auteur).** Les listes d'une interface applicative appliquent le tri qu'elle demande, et la recherche sur les
champs dynamiques ([§81](081-d2-recherche-sur-champs-dynamiques.md)) accepte « contient ». Lève les deux limites du
[§178](178-chiffres-d-une-interface-applicative.md).

- **Tri.** `GET /app/<id>/api/dossiers?sort=<clé>,asc|desc` : `reference`, `createdAt`, `status` ou `fields.<champ>`. `status` trie
  la valeur affichée (statut du dernier processus, à défaut celui du dossier). Un nombre est comparé comme un nombre ; le reste comme
  un texte, dans l'ordre de la base. Les dossiers sans valeur viennent toujours en dernier ; à égalité, l'identifiant départage, pour
  que la pagination reste stable. Sans `sort` : date de mise à jour, la plus récente d'abord. `/api/dossiers` ne change pas.
- **Contient.** `f.<champ>.contains=v`, champ texte seulement, insensible à la casse, `%` et `_` pris à la lettre. Disponible aussi sur
  `/api/dossiers` et l'outil MCP `search_dossiers`, qui partagent la lecture des critères ; il vaut pour les chiffres du §178.
- **Pas de droit nouveau.** Trier révèle un ordre, chercher un fragment révèle un contenu : les deux ne portent que sur un champ
  `searchable` et non sensible, quel que soit le rôle, après le contrôle du droit de lecture sur le type (sans lui, liste vide et rien
  n'est dit du schéma). `GET …/dossier-types/{code}` dit quels champs s'y prêtent (`searchable`).
- **Limite acceptée.** « Contient » et le tri sur un champ n'ont pas d'index : la base lit les dossiers du type. À revoir (index
  trigramme) si un type dépasse quelques centaines de milliers de dossiers.
