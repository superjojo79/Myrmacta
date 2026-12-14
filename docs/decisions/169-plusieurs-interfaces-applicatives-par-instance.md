# §169 — Plusieurs interfaces applicatives par instance

> **Statut :** ouvert · point de premier niveau · [registre](README.md)

**Décision (2026-12-14, l'auteur).** Une instance peut porter **plusieurs interfaces applicatives** (§167), adressées par un
identifiant : `/app/<id>/…` (service du portail : lot suivant). Elles pourront à terme s'appeler l'une l'autre.

- **Identifiant** : celui que déclare `app.yaml` (ligne `id:` de premier niveau, sans guillemets), en kebab-case de 64 caractères au
  plus (`[a-z][a-z0-9-]{0,63}`). C'est la clé de stockage `(tenant_id, app_id)` et la clé de l'entrée `UI_APP` du bundle.
  Une clé qui n'est pas l'identifiant déclaré est refusée au plan (`BLOCKED`), jamais corrigée en silence.
- **Bundle** (format 4 inchangé) : une entrée `UI_APP` par interface ; dans l'archive ZIP, `ui/<id>/…` (l'arborescence y est
  conservée). Un ancien bundle (clé `app`, fichiers à plat sous `ui/`) reste lisible : il est rangé sous l'identifiant de son
  `app.yaml`, refusé s'il n'en déclare pas de valide.
- **Import** : chaque interface est validée et remplacée en bloc, avec sa propre version. Une interface **absente** d'un bundle
  **reste en place** (le retrait explicite viendra d'une action dédiée).
- **Bornes** : 20 interfaces par instance, 32 Mio de fichiers cumulés (unités de texte, minorant des octets), 20 par bundle ; les
  bornes par interface de §167 s'appliquent à chacune. Contrôlées au plan et à l'application ; deux imports simultanés
  pourraient dépasser le plafond d'une interface (administration, un import à la fois).
- **Migration** (changeSet 060) : la ligne existante prend l'identifiant de son `app.yaml`, à défaut `app`.
- **Hors périmètre** : les appels d'une interface à une autre (à cadrer avant tout code : l'identifiant est leur espace de noms
  stable) ; le service HTTP des interfaces (lot suivant).
