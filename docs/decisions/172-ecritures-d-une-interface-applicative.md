# §172 — Écritures d'une interface applicative

> **Statut :** ouvert · point de premier niveau · [registre](README.md)

**Décision (2026-12-22, l'auteur).** La façade `/app/<id>/api/…` de [§171](171-api-de-lecture-d-une-interface-applicative.md) reçoit les
écritures. Elle appelle les cas d'usage existants : **aucun droit nouveau**, et seulement des restrictions (accès à l'interface §170, types de
dossier déclarés, groupes nommés par les rôles de l'interface). Refus d'accès, inconnu ou hors périmètre : le même 404 vide. CSRF requis,
60 écritures par minute et par utilisateur, audit `ui_app_api` sans valeur saisie (la cible d'une réaffectation est journalisée).

- **Tâches.** `tasks/{id}/claim`, `complete` (100 variables au plus), `reassign` (administrateurs et responsable du groupe, §177 ; `assignable-users` sans adresse
  e-mail), `reassign-group` (vers un groupe d'un rôle de l'interface, proposés par `groups`).
- **Détail d'une tâche (A3c.4).** `GET tasks/{id}` rend les champs du schéma de question de la tâche, pour que l'interface puisse
  présenter le formulaire. Mêmes conditions que la clôture (type déclaré, droit d'édition, tâche libre ou assignée à soi), sinon 404 ;
  aucune valeur saisie. Formulaire d'un autre genre : `form` vaut `null`.
- **Création en un geste.** `POST dossiers` (`type`, `label` facultatif, `fields`) crée, ouvre et démarre le processus du type. Le
  démarrage du moteur n'étant pas transactionnel avec le reste, un échec après la création **clôt** le dossier, sauf si un processus est
  encore vivant (le dossier reste, pour l'administrateur). Un brouillon ne peut pas être clos (transition interdite). Processus non
  configuré : 422 sans rien créer.
- **Idempotence.** En-tête `Idempotency-Key` obligatoire (table `ui_creation_key`, par interface et utilisateur, même durée de rétention
  que les clés de démarrage). Même clé : le dossier existant (200) ; envoi en cours : 409 ; autre type : 422. La clé ne compare pas les champs.
- **Modification.** `PATCH dossiers/{id}` (`fields`, `expectedVersion` obligatoire, 409 si périmée).
- **Erreurs de validation** : champ et code seulement.
- **Limites connues.** Pas de borne en octets sur le corps ; le limiteur de débit est par instance ; la réaffectation à une personne ne
  laisse pas de note au dossier (comme `/api`) ; pas de dépôt de pièces.
