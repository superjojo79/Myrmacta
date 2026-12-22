# §173 — Pièces et historique d'un dossier dans une interface applicative

> **Statut :** ouvert · point de premier niveau · [registre](README.md)

**Décision (2026-12-22, l'auteur).** La façade `/app/<id>/api/…` de [§171](171-api-de-lecture-d-une-interface-applicative.md) expose les
pièces et l'historique d'un dossier d'un type déclaré. **Aucun droit nouveau** : les cas d'usage et contrôles de `/api`.

- **Pièces.** `GET dossiers/{id}/documents` (pièces jointes et documents générés, types de pièces, `canEdit`), sans référence de stockage.
  `POST` au même chemin (multipart `file`, `label`, `pieceKey`) : le dépôt de `/api` lui-même (droit d'édition, dossier non clos, types
  autorisés, contenu vérifié, antivirus), CSRF et débit d'écriture du portail. `GET …/documents/{documentId}/content` : droit de lecture,
  la pièce doit appartenir au dossier de l'adresse.
- **Historique.** `GET dossiers/{id}/history` : pièces et notes (libellé seul) pour qui lit le dossier ; étapes et décisions du processus
  **seulement** pour qui les voit par `/api/workflow-links/…/history` (participant ou administrateur).
- **Personnes.** Nom affiché d'un utilisateur connu, sinon rien : jamais d'identifiant, d'adresse ni de lien externe.
- **Limites connues.** 100 éléments et 100 activités au plus (signalé par `truncated`) ; historique du processus le plus récent du dossier ;
  ni génération ni aperçu de document depuis le portail.
