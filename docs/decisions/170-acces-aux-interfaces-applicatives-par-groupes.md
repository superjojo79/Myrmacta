# §170 — Accès aux interfaces applicatives par groupes

> **Statut :** ouvert · point de premier niveau · [registre](README.md)

**Décision (2026-12-14, l'auteur).** Qui ouvre une interface `/app/<id>` est un **réglage d'administration** de l'instance (comme
la configuration des lectures exposées, §168), **hors bundle** : ce n'est pas lu dans `app.yaml`. Complète §169, dont il referme
l'état intermédiaire (« tout connecté voit tout »).

- **Stockage.** Table `ui_app_access (tenant_id, app_id, group_code)` (changeSet 061). Remplacer les fichiers d'une interface (import)
  ne touche pas ce réglage ; l'export du bundle ne le porte pas (une promotion vers un autre environnement exige donc de le régler là).
- **Règle.** Ouvre l'interface : l'administrateur du tenant (rôle `TENANT_ADMIN`), ou un membre (liste ou groupe IdP, §114) d'un groupe
  autorisé. **Aucun groupe autorisé = fermée** (échec fermé, y compris pour une interface nouvellement importée) ; un administrateur
  la voit toujours, pour contrôler avant d'ouvrir.
- **Refus = inconnu.** Coquille et fichiers : un refusé reçoit exactement le 404 d'un identifiant inconnu (statut, corps vide,
  en-têtes). Le contrôle passe **avant** toute lecture de l'interface (existence, empreinte, fichiers) : « refusé » et « inconnu »
  suivent le même chemin.
- **API d'administration** (`TENANT_ADMIN`, CSRF) : `GET /api/ui-apps` (identifiant, version, groupes), `PUT /api/ui-apps/{id}/access`
  (corps `{"groups": [...]}`, remplacement complet). Refus : interface absente (404), groupe inexistant ou code mal formé ou liste
  absente (400), plus de 50 groupes par interface (400). Journal d'audit `ui_app_access` (acteur, interface, nombre de groupes).
- **Limites connues.** Un groupe retiré à un utilisateur côté IdP est pris en compte à sa prochaine connexion (§168) ; un groupe supprimé
  puis recréé sous le même code retrouve l'accès ; l'appartenance aux groupes d'un utilisateur est gardée 10 s (une page charge plusieurs fichiers) : un retrait
  de groupe peut mettre ce délai à jouer. Pour un non-administrateur, l'appartenance est calculée avant de savoir si l'interface existe : refusé
  et inconnu coûtent la même chose.
- **Hors périmètre.** L'écran d'administration (lot suivant, l'API suffit d'ici là) ; l'API de lecture du dossier pour le renderer
  (A3b.2, [§171](171-api-de-lecture-d-une-interface-applicative.md)), qui réutilise cette règle.
