# §197 — Overlays installables par un opérateur et clôture de la feature

> **Statut :** clos · point de premier niveau · [registre](README.md)

[x] clos (2026-12-30, issue [#200](https://github.com/superjojo79/Myrmacta/issues/200) : dernier lot, la feature est
livrée).

**Constat.** Le socle des overlays était livré ([§163](163-overlays-signes-extensions-installees-cote-serveur.md),
[spec 51](../specs/51-overlays.md)) mais un opérateur ne pouvait ni signer un paquet (aucun outil) ni suivre un guide
(absent de `DEPLOIEMENT.md`, variables `APP_OVERLAYS_*` absentes des gabarits `.env`), la spec 51 promettait « jamais
interprété » alors que Chicory 1.7.5 replie silencieusement sur l'interpréteur les fonctions trop grandes pour une
méthode JVM (vérifié : `MachineFactoryCompiler.compile` utilise `InterpreterFallback.WARN`), et l'API hôte v1 n'était
l'objet d'aucun engagement écrit.

**Décisions (l'auteur, 2026-12-30, sur les recommandations du document de travail de #200, dont deux écarts assumés :
l'API hôte v1 est figée et non expérimentale, et un écran tiers reste possible pour un client qui ajoute lui-même la clé
du signataire).**

- **D-OVERLAY-SIGN — l'opérateur signe avec sa propre clé.** Myrmacta ne distribue aucune clé, n'impose pas
  d'expiration, ne signe rien : la signature dit qui assume le code (D-OVERLAY-TRUST). Outil livré sans dépendance
  nouvelle : `scripts/overlay-sign.sh` (programme mono-fichier `scripts/OverlaySign.java`, JDK 17+ pour Ed25519 natif ;
  sous Windows, Git Bash/WSL, ou `java scripts/OverlaySign.java` en direct puis ACL à la main). `keygen` crée la paire
  Ed25519 (PKCS#8 base64, droits `0600` dès la création quel que soit l'umask, jamais écrasée — même à travers un lien
  symbolique —, jamais dans un dépôt git — dossier ou fichier `.git` : dépôt, worktree, sous-module —, jamais affichée)
  et rend la clé publique au format de `app.overlays.trusted-keys` ; `keygen` ne connaît pas le répertoire des
  overlays : le garder hors de ce répertoire est une consigne de l'opérateur, que `sign` contrôle (clé refusée si son
  chemin réel est dans le dossier du paquet ou dans son parent). `sign` vérifie l'empreinte du module, affiche un
  résumé nettoyé du paquet (id, version, signataire, empreinte, plafonds) avant de signer, traite les fichiers du
  paquet comme hostiles (liens et fichiers non réguliers refusés, taille contrôlée avant lecture, `overlay.sig`
  jamais écrasé, écrit via un fichier temporaire puis déplacement atomique) et écrit `overlay.sig` (préfixe de domaine
  puis manifeste, D-OVERLAY-PACKAGE). Rotation : voir le guide (§22 de `DEPLOIEMENT.md`). Un test exécute l'outil réel
  et prouve que sa sortie est acceptée par `OverlayPackageVerifier`, et qu'un paquet modifié après signature est
  refusé.
- **D-OVERLAY-V1 — l'API hôte v1 est figée** (pas expérimentale) : seuls des ajouts compatibles sont permis (champ de
  manifeste facultatif, code d'échec nouveau) — **compatibles pour les paquets existants uniquement** : un paquet qui
  utilise un champ nouveau exige une instance qui le connaît, une instance plus ancienne le refuse (`MANIFEST_INVALID`) ;
  une instance qui supporte une v2 **devra accepter les manifestes
  `apiVersion: 1` avec leur sémantique v1** — l'égalité stricte d'aujourd'hui est le comportement des instances v1.
  Un test de contrat (`OverlayHostApiV1ContractTest`) échoue si v1 change : version, préfixe de domaine de signature,
  ABI de l'invité (import `env.put`, exports, codage du résultat), codes d'échec et messages fixes, plafonds par défaut
  et maximum absolu, noms exacts des champs JSON du manifeste et du bloc `limits` (six champs, ni plus ni moins) et
  refus d'un champ inconnu. **Statut de `env.put`** : publiée en v1, mais la brique BPMN refuse aujourd'hui tout appel qui
  rend des pièces (D-OVERLAY-BPMN) — une fonction publiée sans usage tant que la reprise des pièces n'existe pas
  (issue #330). **Non garantis** : les performances et les plafonds fixés par l'opérateur (`ceiling-*`, refus
  `LIMITS_ABOVE_CEILING`), ni le comportement d'un paquet sans `limits` quand le plafond de l'opérateur est en
  dessous des plafonds par défaut (refus).
- **Jamais d'interpréteur, à la lettre.** Le repli `WARN` de Chicory est neutralisé :
  `MachineFactoryCompiler.builder(...).withInterpreterFallback(FAIL)` dans le runtime des overlays **et** le validateur
  d'interface embarqué. Un module dont une fonction ne tient pas dans une méthode JVM est refusé au chargement, code
  `FUNCTION_TOO_LARGE` (l'interprété est ~100 fois plus lent, mesuré §163) ; un test le prouve sur un module à fonction
  trop grande, construit sans outil externe.
- **Pas de démonstration ZIP ni de reprise des pièces** (issues #200/#330) : reste en priorité basse ; les mesures du
  prototype sont conservées au [§163](163-overlays-signes-extensions-installees-cote-serveur.md).
- **Overlay Java abandonné définitivement** : Java 25 n'a plus de bac à sable (JEP 486), un jar accède à tout dans
  l'instance (§163, constat 1). Ce qui exige une bibliothèque Java entre par un connecteur du dépôt, revu, ou par un
  service externe (http-rest).
- **Aucun nouveau point d'extension** (connecteur, fonction JSONata, templates, appel de connecteur par l'hôte) avant
  un cas réel documenté.
- **Licence des overlays tiers (issue #331)** : un overlay qui n'utilise que l'API hôte garde la licence de son auteur ;
  exécuter Myrmacta reste soumis à sa licence. La précision dans `LICENSING.md` et l'addendum (relecture d'un juriste)
  reste à faire dans l'issue, sans urgence tant qu'aucun tiers n'écrit d'overlay — aucun fichier de licence n'est
  touché ici.
- **Pas d'écran tiers par défaut (issue #329)** : refusé par défaut — Myrmacta n'accepte aucun écran fourni par un
  tiers ; possible pour un client qui ajoute lui-même la clé publique du signataire à son instance, comme pour les
  modules WebAssembly (l'opérateur décide à qui il fait confiance). Tout cadrage (confinement navigateur, CSP
  `frame-src`, protocole de messages borné) passe par l'issue [#329](https://github.com/superjojo79/Myrmacta/issues/329),
  ouverte, avant tout code.
- **Clôture de #200** : le document de travail `docs/ai/2026-12-08-overlays.md` et le dossier du spike
  `docs/ai/2026-12-08-overlays-spike/` sont supprimés ; les mesures encore utiles du prototype ZIP sont reportées au
  [§163](163-overlays-signes-extensions-installees-cote-serveur.md), qui reste la référence, et les liens corrigés.

**Guide opérateur.** [DEPLOIEMENT.md §22](../guides/DEPLOIEMENT.md) : activation, répertoire, clés (création,
rotation, révocation, plusieurs nœuds), dimensionnement mémoire, refus `BUSY`, ce que la v1 ne garantit pas ;
variables `APP_OVERLAYS_*` dans `.env.example`, `.env.local.example` et GETTING-STARTED.

**Impacte :** spec [51](../specs/51-overlays.md) (figage v1, refus `FUNCTION_TOO_LARGE`, statut de `env.put`),
`ChicoryOverlayRuntime`, `ChicoryUiValidator`, `scripts/overlay-sign.sh`, `scripts/OverlaySign.java`, tests
(`ChicoryOverlayModuleChecksTest`, `ChicoryUiValidatorTest`, `OverlaySignToolTest`,
`OverlayHostApiV1ContractTest`), `.env.example`, `.env.local.example`, `docs/guides/DEPLOIEMENT.md` (§2, §22),
`docs/guides/GETTING-STARTED.md` (§3), [§89](089-lc6-scripts-en-bac-a-sable.md) (renvoi), `docs/decisions/identifiants.md`.
