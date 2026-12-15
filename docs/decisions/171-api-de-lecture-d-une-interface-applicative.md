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
  vide. Débit : 600 appels par minute et par utilisateur, comptés avant tout contrôle, sondages compris (429 au-delà) ; audit `ui_app_api` de chaque appel, refusés compris (opération, résultat et identifiant du dossier pour le détail et les relations, jamais de valeur). Interface occupée (§169) : 503 `Retry-After`. Toute autre route sous `/app/<id>/api/` : 404 vide.
- **Points d'appel.** `me` (identifiant, nom, rôles de l'interface dont l'utilisateur est membre d'un groupe ; un administrateur les a
  tous), `dossier-types/{code}`, `dossiers?type=…` (50 par page au plus, 10 colonnes au plus demandées par `columns=a,b` et lues avec le
  droit de l'utilisateur ; **jamais un champ sensible dans une liste** ; une ligne purgée entre la recherche et la lecture disparaît sans faire échouer la page ; sans droit de lecture sur le type, une page vide ; filtres `f.<champ>` de l'API existante), `dossiers/{id}` (seuls les champs que le type déclare ; les sensibles sont masqués pour tout autre qu'un administrateur, comme par `/api/dossiers/{id}`),
  `dossiers/{id}/relations`, `tasks` (A3b.2b : les tâches de l'utilisateur, les siennes et les tâches libres de ses groupes, comme `/api/workflow-tasks/mine`, limitées aux dossiers des types déclarés ; 25 par page au plus car chaque ligne relit le dossier ; le filtre s'applique après la pagination, donc une page peut être creuse ou vide sans être la dernière : le client continue tant que `hasMore` ; aucun total, il compterait des tâches hors périmètre ; `claimed` et `mine`, jamais l'identifiant d'un autre utilisateur ; un dossier illisible est écarté). Limite connue : le coût par ligne (lectures du cas d'usage puis du dossier) disparaîtrait en exposant le type de dossier dans la tâche. Le détail d'une tâche, avec son formulaire, demande un cas d'usage de lecture par identifiant (lot suivant).
- **Format.** Celui de Myrmacta (types de champ, statuts, relations de la plateforme), non celui d'un client : l'adaptation au contrat du
  renderer est du côté du renderer.
- **Suite.** Tâches (A3b.2b), historique, vue de processus et export (A3b.2c), agrégats et ACL par champ (J2b), écritures (A3c).
- **Limites connues.** La liste avec colonnes lit chaque dossier de la page (50 au plus) : lecture en lot à prévoir ; `app.yaml` est relu avec
  l'interface entière (lecture allégée à prévoir) ; en YAML 1.1, un code de type tel que `ON`, `NO` ou `0123` se lit comme booléen ou entier et
  est ignoré (le mettre entre guillemets) ; un appel anonyme reçoit une redirection vers la connexion (et non un 401).
