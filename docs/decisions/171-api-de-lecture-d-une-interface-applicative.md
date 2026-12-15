# §171 — API de lecture d'une interface applicative

> **Statut :** ouvert · point de premier niveau · [registre](README.md)

**Décision (2026-12-15, l'auteur).** Une interface applicative (§167, §169) lit les dossiers par une **façade en lecture seule**
`GET /app/<id>/api/…`, au-dessus des cas d'usage existants. Les écritures (créer, modifier, prendre ou terminer une tâche) sont un lot
séparé, après les lectures.

- **Aucun droit nouveau.** Mêmes droits par type de dossier que `/api/dossiers` (ACL de type, rôles du tenant) : l'utilisateur ne lit rien
  par la façade qu'il ne puisse lire par l'API existante. La façade ne fait que **restreindre** : à ce que l'interface déclare.
- **Périmètre déclaré.** Le serveur lit deux entrées de `ui/app.yaml` (lecture bornée : 64 Kio, profondeur, alias, clés dupliquées,
  types étendus ; hors forme = rien de déclaré) : `dossier-types` (les types lisibles ; tout autre type, dossier d'un autre type ou
  relation vers un autre type = 404 ou écarté) et `roles` (identifiant → groupes `maps-to`, pour `me`).
- **Accès à l'interface (§170) avant tout appel** : refusé, inconnu, type non déclaré, dossier hors périmètre ou sans droit : le même 404
  vide. Débit : 600 appels par minute et par utilisateur (429 au-delà) ; audit `ui_app_api` (opération et résultat, jamais de valeur).
- **Points d'appel.** `me` (identifiant, nom, rôles de l'interface dont l'utilisateur est membre d'un groupe ; un administrateur les a
  tous), `dossier-types/{code}`, `dossiers?type=…` (50 par page au plus, 10 colonnes au plus demandées par `columns=a,b` et lues avec le
  droit de l'utilisateur ; **jamais un champ sensible dans une liste** ; filtres `f.<champ>` de l'API existante), `dossiers/{id}`,
  `dossiers/{id}/relations`.
- **Format.** Celui de Myrmacta (types de champ, statuts, relations de la plateforme), non celui d'un client : l'adaptation au contrat du
  renderer est du côté du renderer.
- **Suite.** Tâches (A3b.2b), historique, vue de processus et export (A3b.2c), agrégats et ACL par champ (J2b), écritures (A3c).
