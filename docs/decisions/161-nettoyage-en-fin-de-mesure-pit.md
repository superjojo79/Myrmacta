# §161 — Nettoyage des PostgreSQL embarqués en fin de mesure PIT

> **Statut :** clos · point de premier niveau · [registre](README.md)

Clos le 2026-12-07 (issue #196, poste Windows). Le nettoyage au démarrage (§160) ne couvre pas deux cas : les orphelins
des dernières JVM d'une mesure restent jusqu'au démarrage suivant, et sous Windows `ProcessHandle.info().commandLine()`
est vide pour tous les processus (0 sur 487 relevés), donc aucun processus n'y est reconnu. Après une mesure complète
avec le §160, 24 processus `postgres` embarqués restaient.

**D-EMBEDDED-PG-REAP-END** — `scripts/mutation.sh` lance PIT puis `EmbeddedPostgresReaper`, aussi quand PIT échoue :

- les critères de sélection restent ceux du §160 (`embedded-pg` ou `epg` + chiffres sous le temporaire, verrou
  `epg-lock`) ; seule la source de la ligne de commande change sous Windows : `Get-CimInstance Win32_Process` ;
- sous Windows, le parent du postmaster est un `cmd.exe` laissé par `pg_ctl`, qui survit à la JVM : quand le parent
  est un `cmd.exe` et que la ligne de commande porte un répertoire `epg`, seul le verrou `epg-lock` décide ;
- un cluster dont le verrou est tenu (autre build en cours), un cluster persistant hors du temporaire et un PostgreSQL
  installé ne sont pas sélectionnés ;
- le script échoue s'il reste un orphelin.

Choisi par Benoit contre l'assouplissement du critère (« pas d'accumulation d'une mesure à l'autre »). Écarté :
interroger CIM à chaque démarrage de base de test, qui allongerait le démarrage des JVM esclaves et risquerait de
ramener des `TIMED_OUT` (#189). Le workflow GitHub `mutation.yml` ne change pas : ses runners sont jetables.

**Impacte :** `docs/specs/47-postgresql-embarque-tests-demo.md`, `docs/guides/GETTING-STARTED.md`.
