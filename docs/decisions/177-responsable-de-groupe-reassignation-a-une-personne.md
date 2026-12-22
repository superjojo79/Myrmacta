# §177 — Responsable de groupe : confier une tâche à une personne

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-22, l'auteur).** En plus des administrateurs (`TENANT_ADMIN`, `WORKFLOW_ADMIN`), le **responsable désigné**
d'un groupe d'utilisateurs ([§114](114-groupes-d-utilisateurs-et-assignation-par-groupe.md)) confie à une personne une tâche de ce
groupe. Écartés : un nouveau rôle de l'IdP par type de dossier (droit trop large), et tout éditeur du dossier.

- **Désignation.** `TENANT_ADMIN` seul, dans l'écran des groupes (`PUT`/`DELETE /api/user-groups/{code}/responsibles/{userId}`,
  table `user_group_responsible`, changeSet 065). Un utilisateur de l'annuaire, membre ou non du groupe ; 20 au plus par groupe.
  Comme les membres, les responsables ne voyagent pas dans un bundle.
- **Quelles tâches.** La tâche a ce groupe parmi ses groupes candidats, et le responsable peut **modifier** le dossier. Une tâche sans
  groupe reste aux administrateurs.
- **À qui.** Un membre (listé ou groupe de l'IdP) d'un de ces groupes, qui peut modifier le dossier.
- **Noms visibles.** Ces seules personnes, sans adresse e-mail (`GET /api/workflow-links/{id}/assignable-users?taskId=…`).
- **Trace.** Une note au dossier (`event=TASK_PERSON_REASSIGNED`). La réassignation par un administrateur n'en écrit toujours pas.
- **Écrans.** La liste des tâches d'un dossier rend `reassignable` par tâche. Le portail applicatif (§172) suit le même droit.

**Conséquence assumée.** La réaffectation à un groupe reste ouverte à tout éditeur du dossier (D-GROUP-REASSIGN) : un responsable,
qui est éditeur, peut donc amener dans son groupe une tâche d'un dossier qu'il peut modifier, puis la confier. Les deux gestes sont
tracés au dossier.

**Limites connues.** Le contrôle et l'écriture ne sont pas verrouillés : une réaffectation à un autre groupe faite entre les deux
laisse passer la désignation (les deux restent tracées). Comme pour les membres, deux administrateurs qui modifient le même groupe en
même temps peuvent s'écraser. Le portail ne liste que ses propres tâches et les tâches libres : reprendre depuis le portail la tâche déjà prise
par un collègue demande un écran « tâches de mon équipe », non livré.
