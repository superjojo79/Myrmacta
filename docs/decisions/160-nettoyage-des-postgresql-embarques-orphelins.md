# §160 — Nettoyage des PostgreSQL embarqués orphelins

> **Statut :** clos · point de premier niveau · [registre](README.md)

Clos le 2026-12-06 (issue #196, mesure sur Linux). Le postmaster lancé par zonky `embedded-postgres` 2.2.3 est
détaché par `pg_ctl` : `ProcessHandle.parent()` vaut le pid 1 **alors que la JVM de test est encore vivante**. Après
`kill -9` de cette JVM, le même postmaster (et ses fils) continuent, avec `max_connections=800`. Le shutdown hook de
zonky ne tourne pas. `cleanOldDataDirectories` ne balaie que les sous-dossiers de `{tmpdir}/embedded-pg` vieux de plus
de dix minutes, pas le répertoire de données `{tmpdir}/epg` + chiffres, et ne stoppe pas un postmaster encore vivant.
Aucune option zonky ne fait mourir le serveur avec son parent.

**D-EMBEDDED-PG-ORPHAN** — au démarrage de l'instance de test (`EmbeddedPostgresSupport`), avant `EmbeddedPostgres.builder()` :

- un processus n'est arrêté que si sa ligne de commande contient, sous `java.io.tmpdir`, le segment `embedded-pg` ou un
  répertoire `epg` suivi de chiffres, **et** que la JVM propriétaire n'est plus là ;
- la JVM est encore là si le parent immédiat est vivant et n'est pas le pid 1 (JVM, `pg_ctl`, `initdb`, ou le
  postmaster pour un fils), **ou** si le fichier `epg-lock` du répertoire `-D` est tenu (ou illisible) ;
- le pid 1 seul ne suffit pas : il est le parent du postmaster d'un cluster **en cours** comme d'un orphelin ;
- ligne de commande nulle ou vide : pas sélectionné (pas d'élargissement, y compris si Windows ne la fournit pas) ;
- arrêt par `destroy()` puis, après au plus cinq secondes, `destroyForcibly()` sur ce qui correspond encore ;
- le répertoire de données n'est supprimé que s'il est un enfant direct réel du temporaire, nommé `epg` + chiffres,
  sans lien symbolique, verrou libre, postmaster mort, et qu'aucun processus vivant ne le référence. `{tmpdir}/embedded-pg`
  (les binaires) n'est pas effacé.

Écarté : baisser `pit.threads` ou allonger les timeouts ; tuer tout `postgres` de la machine ; modifier `src/main` ou
`ZonkyEmbeddedDbLauncher`. Un PostgreSQL externe unique (`MYRMACTA_TEST_PG_URL`) reste possible et facultatif : aucune
JVM esclave ne démarre alors d'embarqué.

**Impacte :** `docs/specs/47-postgresql-embarque-tests-demo.md`, `docs/guides/GETTING-STARTED.md`.
