# §179 — Des listes à la place des identifiants à saisir

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-23, l'auteur).** Partout où l'interface demandait l'identifiant d'un objet qui existe déjà (workflow, type de
dossier, utilisateur, table de décision, modèle, formulaire de tâche, champ du dossier, groupe, fuseau), elle propose une liste,
filtrée par les choix déjà faits quand c'est possible. Les identifiants qu'on **crée** (code d'un type, clé d'un schéma, d'un
modèle, d'un groupe…) restent saisis.

- La saisie libre reste possible quand la liste est indisponible (chargement, droit manquant, rien à proposer), et, via
  « Autre valeur… », quand une valeur hors liste est légitime (workflow créé plus tard, utilisateur jamais connecté).
- Une valeur déjà écrite et absente de la liste reste visible, marquée « introuvable ».
- **D-EDIT-SCOPE est amendée** : `flowable:candidateGroups` se choisit désormais sur une tâche humaine, dans l'éditeur BPMN
  (un seul groupe) et dans le concepteur de parcours (étape « Question »). `assignee` reste absent. Une tâche externe n'a pas de
  groupe (§68). Sans choix, le groupe destinataire du lien de workflow s'applique comme avant (D-GROUP-LINK).
- Choisir un groupe ne donne aucun droit : voir et prendre la tâche demande toujours les droits de [§114](114-groupes-d-utilisateurs-et-assignation-par-groupe.md).
