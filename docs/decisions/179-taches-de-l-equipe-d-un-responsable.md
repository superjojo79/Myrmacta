# §179 — Tâches de l'équipe d'un responsable dans une interface applicative

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-23, l'auteur).** Dans une interface applicative ([§172](172-ecritures-d-une-interface-applicative.md)), le
responsable désigné d'un groupe ([§177](177-responsable-de-groupe-reassignation-a-une-personne.md)) voit les tâches de ce groupe
**déjà prises** par quelqu'un, en plus des tâches libres, et peut les reprendre ou les confier. Complète la limite notée au §177.

- **Liste.** `GET /app/<id>/api/team-tasks` : tâches actives dont un groupe candidat est un groupe dont l'utilisateur est
  responsable, sur un dossier d'un type déclaré qu'il peut **modifier**. Qui ne répond d'aucun groupe reçoit une liste vide,
  administrateur compris (les droits d'administration restent ceux de `/api`). La personne qui tient la tâche y est nommée,
  sans adresse e-mail (`assigneeName`). `GET …/tasks` ne change pas.
- **Détail.** `GET …/tasks/{id}` ouvre la tâche d'un collègue au même responsable en lecture seule (`readOnly`) : aucun
  formulaire, `canTakeOver` s'il peut se la confier (membre du groupe qui peut modifier le dossier). La clôture reste refusée.
- **Reprendre ou confier.** La réassignation à une personne du §177, sans changement de droit : reprendre, c'est se la confier,
  et la note au dossier est écrite.
- **Portée.** Le portail applicatif seulement ; la liste « Mes tâches » de l'application principale ne change pas.

**Limites connues.** La liste est paginée avant le filtre par droit sur le dossier : une page peut être creuse (comme
`…/tasks`). Le nom affiché vient de l'annuaire local ; faute de nom, l'identifiant, et rien s'il a la forme d'une adresse e-mail.
La pagination avant filtre laisse deviner au responsable le nombre de tâches de son groupe sur des dossiers qu'il ne peut pas
modifier (pages creuses), sans aucun contenu.
