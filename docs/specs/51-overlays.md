# Overlays WebAssembly signés

> Extension d'une instance par du code signé, confiné dans la JVM. Décisions : [§163](../decisions/163-overlays-signes-extensions-installees-cote-serveur.md) (option B), [§197](../decisions/197-overlays-installables-par-un-operateur.md) (installation par l'opérateur, figage de l'API hôte v1, clôture), issue #200. La reprise des pièces est livrée avec l'issue #330 ([§200](../decisions/200-reprise-des-pieces-deposees-par-un-overlay.md)). Une flavor reste de la donnée ; un overlay lève le plafond « service externe derrière un connecteur http-rest » ([§158](../decisions/158-contrats-de-requete-et-de-reponse-http-rest.md)) **sans** le remplacer : le service externe reste la voie par défaut.

## Ce que livre la feature (clos par §197)

Le socle (lot 1) : paquet signé, vérification, chargement au démarrage, exécution bornée. Le lot 2 ajoute le **seul point d'extension** : la brique BPMN « Appeler un overlay » (voir plus bas). Rien n'est appelable depuis une expression ou l'interface ; `requires.overlays` à l'import est décrit plus bas. Le dernier lot (§197) livre l'installation par l'opérateur : outil de signature (`scripts/overlay-sign.sh`), guide ([DEPLOIEMENT.md §22](../guides/DEPLOIEMENT.md)), figage de l'API hôte v1. La reprise des pièces déposées est livrée avec l'issue #330 (§200) ; l'overlay ZIP de démonstration et son écran sont livrés par le même lot (issue #330 ; volet ZIP/démo détaillé dans [flavors/demonstration-zip/SPEC.md](../../flavors/demonstration-zip/SPEC.md)). L'overlay Java est abandonné (§197) ; pas d'écran tiers par défaut (issue #329, §197).

**Désactivé par défaut** (`app.overlays.enabled=false`) : aucun fichier lu, aucun module compilé, tout appel est refusé (`NOT_LOADED`).

## Paquet et confiance (D-OVERLAY-PACKAGE, D-OVERLAY-TRUST)

Un overlay est un dossier `<app.overlays.directory>/<id>/` de trois fichiers :

| Fichier | Contenu |
|---|---|
| `overlay.json` | Manifeste strict (champs connus, sans doublon, 16 Kio au plus) : `id` (`[a-z][a-z0-9-]{1,63}`, égal au nom du dossier), `version` (X.Y.Z), `apiVersion` (1), `signer`, `wasmSha256`, `description` (≤ 200), `limits` (facultatif, six champs ensemble) |
| `overlay.wasm` | Module WebAssembly (`app.overlays.max-module-bytes`, 8 Mio par défaut, 32 Mio au plus) |
| `overlay.sig` | Signature Ed25519 brute (64 octets) calculée sur `"myrmacta-overlay-v1\0"` suivi des octets du manifeste (séparation de domaine : cette signature ne vaut pour aucun autre usage de la même clé) ; le manifeste porte le SHA-256 du module, la signature couvre donc le module |

Vérification, dans cet ordre, avant tout chargement : tailles ; signature par une clé de `app.overlays.trusted-keys` (le manifeste n'est lu **qu'après** : un manifeste non signé n'atteint pas l'analyseur JSON) ; clé non révoquée (`revoked-keys`) ; `signer` du manifeste égal à la clé qui a signé ; empreinte du module égale à `wasmSha256` et absente de `revoked-hashes` ; `limits` sous le plafond `ceiling-*`. Chaque refus a un code fixe (`SIGNATURE_INVALID`, `KEY_REVOKED`, `SIGNER_MISMATCH`, `HASH_MISMATCH`, `HASH_REVOKED`, `LIMITS_ABOVE_CEILING`, `MANIFEST_INVALID`, `MODULE_TOO_LARGE`) et **aucun message ne recopie le paquet**.

La signature dit qui assume le code ; elle ne le confine pas. Les clés sont celles de l'instance (une instance par tenant, n° 13), posées par configuration, jamais par une requête. Un paquet refusé est journalisé (nom du dossier nettoyé des caractères de contrôle, code) sans bloquer les autres ni le démarrage.

**Outil de signature (§197).** L'opérateur signe avec sa propre clé : `scripts/overlay-sign.sh keygen <clé>` (paire Ed25519, clé privée à droits restreints, jamais dans le dépôt ni dans le répertoire des overlays, jamais affichée ; la clé publique s'affiche au format de `app.overlays.trusted-keys`), puis `scripts/overlay-sign.sh sign <clé> <dossier>` (vérifie l'empreinte du module, écrit `overlay.sig` sur le préfixe de domaine puis le manifeste). Aucune clé du projet, pas d'expiration. Pas à pas et rotation : [DEPLOIEMENT.md §22](../guides/DEPLOIEMENT.md) ; un test exécute l'outil réel et prouve que sa sortie passe `OverlayPackageVerifier`, et qu'un paquet modifié après signature est refusé.

## Exécution confinée (D-OVERLAY-RUNTIME, D-OVERLAY-LIMITS, D-OVERLAY-HOST-API)

Le module est compilé en bytecode une fois au chargement (Chicory AOT ; l'interpréteur est environ 100 fois plus lent, il n'est jamais utilisé : un module dont une fonction ne tient pas dans une méthode JVM est **refusé au chargement**, code `FUNCTION_TOO_LARGE` — le repli silencieux de Chicory est désactivé, [§197](../decisions/197-overlays-installables-par-un-operateur.md) ; le validateur d'interface embarqué suit la même règle). Chaque appel a **sa propre instance**, sans état entre deux appels.

**Contrôles au chargement.** Le seul import admis est `env.put` ; une table au-delà de 65 536 entrées ou plus de 1 000 globales refuse le module ; tout autre import refuse le module (un import non fourni refuse de toute façon l'instanciation) ; une fonction trop grande pour une méthode JVM refuse le module (`FUNCTION_TOO_LARGE`). Exports exigés, avec leur signature : `memory`, `alloc(i32)->i32`, `dealloc(i32,i32)`, `process(i32,i32)->i64`. Une mémoire déclarée au-delà du plafond de pages refuse le module **avant** toute instance : sans limite, un module qui déclare 4 Gio épuise le tas de la JVM à l'instanciation (mesuré).

**Plafonds d'un appel** (`OverlayLimits`, valeurs par défaut du plafond d'instance ; maximum absolu entre parenthèses) :

| Plafond | Défaut | Maximum |
|---|---|---|
| Mémoire (pages de 64 Kio) | 1 024 (64 Mio) | 8 192 (512 Mio) |
| Délai | 10 s | 120 s |
| Entrée | 16 Mio | 128 Mio |
| Dépôts (nombre) | 200 | 1 000 |
| Dépôts (octets, au total) | 64 Mio | 256 Mio |
| Résultat | 64 Kio | 1 Mio |

Le délai demandé par un manifeste a un plancher de 50 ms (`OverlayLimits.MIN_TIMEOUT_MILLIS`) : en dessous, un appel peut expirer avant que son fil n'ait démarré ; un tel manifeste est refusé. Un manifeste sans `limits` demande les plafonds par défaut ci-dessous : il est refusé (`LIMITS_ABOVE_CEILING`) sur toute instance dont le plafond est en dessous. À l'échéance le fil de l'appel est interrompu (mesuré à moins d'une milliseconde ; vérifié sur du code compilé en bytecode pour des boucles imbriquées, des boucles qui appellent une fonction ou l'allocateur du module, et un appelant lui-même interrompu) et l'appelant reçoit `TIMEOUT`. Deux créneaux de simultanéité, rendus seulement lorsque le fil a réellement fini : celui de l'**overlay** (`app.overlays.max-concurrent-per-overlay`, 1 par défaut) puis celui de l'**instance** (`app.overlays.max-concurrent`, 2 par défaut, tous overlays confondus). Un overlay lent ou appelé en rafale ne prend donc pas tout le budget ; un refus sur l'overlay ne consomme rien du budget d'instance. Au-delà l'appel est refusé tout de suite (`BUSY`), sans file d'attente.

**Contrat de l'invité.** L'hôte copie l'entrée dans la mémoire de l'invité (`alloc` ; un pointeur nul rendu par `alloc` est un refus : `TRAP`), appelle `process(adresse, longueur)` et lit le résultat `(adresse << 32) | longueur` (JSON, au plus `maxResultBytes`, lu seulement après contrôle de la longueur ; un résultat de longueur nulle passe le runtime et devient `RESULT_INVALID` côté brique). L'overlay dépose ses pièces par `env.put(nom_ptr, nom_len, données_ptr, données_len)` : elles vont dans une **zone de transit** propre à l'appel.

**Tout ou rien.** Les dépôts ne sont rendus que si l'appel se termine normalement. Un dépôt hors règles (nom non sûr : absolu, `..`, `.`, vide, `\`, `:`, caractère de contrôle, de format, séparateur de ligne, non attribué, substitut ou à usage privé, segment finissant par `.` ou espace, segment de plus de 100 ou nom de plus de 200 caractères ; doublon, y compris à la casse ou à la normalisation Unicode près ; **collision de préfixe** : un nom sous un fichier déjà déposé (`a` puis `a/b`) ou qui prend le nom d'un dossier implicite (`a/b` puis `a`) ; nombre ou volume dépassé) fait échouer l'appel **entier** (`DEPOSIT_REFUSED`) **immédiatement**, même si l'overlay ignore le code de retour. Un appel interrompu, en échec ou refusé ne rend aucun dépôt. Un résultat `{"ok":false}` est un résultat, pas une exception : la brique BPMN jette la zone de transit (aucune pièce reprise).

**Échecs** (`OverlayFailure`, message fixe par code, jamais d'entrée, de sortie ni de message de l'overlay) : `NOT_LOADED`, `BUSY`, `INPUT_TOO_LARGE`, `TIMEOUT`, `MEMORY`, `TRAP`, `DEPOSIT_REFUSED`, `RESULT_INVALID`.

## API hôte v1 : engagement de compatibilité (§197, D-OVERLAY-V1)

L'API hôte **v1 est figée** (pas expérimentale) : `apiVersion`, manifeste, préfixe de domaine de la signature, ABI de l'invité (import unique `env.put`, exports, codage du résultat `(adresse << 32) | longueur`), codes d'échec et leurs messages fixes, plafonds par défaut et maximum absolu. Le test de contrat `OverlayHostApiV1ContractTest` échoue si l'un d'eux change : il fige aussi les noms exacts des champs JSON du manifeste (`id`, `version`, `apiVersion`, `signer`, `wasmSha256`, `description`, `limits`) et du bloc `limits` (`memoryPages`, `timeoutMillis`, `maxInputBytes`, `maxDeposits`, `maxDepositBytes`, `maxResultBytes` — les six, ni plus ni moins), et le refus d'un champ inconnu.

- **Ajouts seulement, et compatibles pour les paquets existants uniquement** : un champ de manifeste facultatif, un code d'échec nouveau, une tolérance plus large. Un paquet existant, signé avec les champs ci-dessus, reste accepté après un ajout ; **un paquet qui utilise un champ nouveau exige une instance qui le connaît** — une instance plus ancienne le refuse (`MANIFEST_INVALID` : champ inconnu, ou bloc `limits` qui ne compte pas exactement les six champs). Une instance qui supporte une **v2** devra **accepter les manifestes `apiVersion: 1`** avec leur sémantique v1 (l'égalité stricte d'aujourd'hui est le comportement des instances v1).
- **`env.put`** fait partie de v1 et y reste ; la brique BPMN reprend les pièces déposées par un appel réussi comme éléments du dossier (§200, D-OVERLAY-PIECES).
- **Non garantis** : les performances (l'AOT est un choix d'implémentation), les plafonds fixés par l'opérateur (`ceiling-*`, un manifeste au-dessus est refusé `LIMITS_ABOVE_CEILING`), le comportement d'un paquet sans `limits` sur une instance dont le plafond est en dessous des plafonds par défaut (refus).

## Configuration

`app.overlays.*` (voir `application.yml`) : `enabled`, `directory`, `trusted-keys[].id` / `.public-key` (Ed25519, X.509, base64), `revoked-keys`, `revoked-hashes`, `max-concurrent`, `max-concurrent-per-overlay`, `max-module-bytes`, `ceiling-memory-pages`, `ceiling-timeout-millis`, `ceiling-max-input-bytes`, `ceiling-max-deposits`, `ceiling-max-deposit-bytes`, `ceiling-max-result-bytes`, `extra-piece-content-types` (types MIME supplémentaires acceptés pour les pièces reprises, en plus de `app.dossier.attachment.allowed-content-types` ; défaut `application/json`, liste vide pour retirer cette exception). Une clé révoquée qui n'est pas une clé de confiance refuse le démarrage (coquille). Les clés de confiance en double sont refusées ; à signature valide par une clé révoquée, le refus est `KEY_REVOKED`. Activé sans répertoire (inexistant ou non dossier) ou sans clé, ou avec une clé illisible, l'instance refuse de démarrer.

## Brique BPMN « Appeler un overlay » (D-OVERLAY-BPMN)

Bloc `call-overlay`, `serviceTask` `flowable:delegateExpression="${overlayCallTask}"`, **toujours asynchrone** (`flowable:async="true"`), jamais multi-instance (refusé au déploiement et à l'exécution). Attributs **littéraux** obligatoires, jamais relus depuis une variable de process :

| Attribut | Contenu |
|---|---|
| `overlayId` | identifiant de l'overlay installé (`[a-z][a-z0-9-]{1,63}`) |
| `overlayInput` | expression métier bornée (JSONata borné, spec 40) dont le résultat, écrit en JSON, est l'entrée de l'overlay ; racine `dossier` (champs déclarés et non sensibles), `connectorResult`, `variables`, `now` ; 2 000 caractères ; validée au déploiement |
| `overlayResult` | nom de la variable de résultat (mêmes règles que `formulaResult` ; au plus 58 caractères, car `<nom>Ok` est écrite aussi) |

Après l'appel : `<overlayResult>` est le **texte JSON** du résultat (objet, sans clé en double, sans reste, au plus 64 Kio) et `<overlayResult>Ok` un booléen, vrai si et seulement si le résultat porte `"ok": true`. Une passerelle route sur `${extractionOk == true}`. Un refus métier de l'overlay (`{"ok":false,…}`) est un résultat, pas un incident.

**Incidents** (job rejouable, message `<activité>: overlay <id> failed: <CODE>` sans entrée, sortie ni message de l'invité) : tout code d'`OverlayFailure` (`NOT_LOADED`, `BUSY`, `TIMEOUT`, `MEMORY`, `TRAP`, `INPUT_TOO_LARGE`, `DEPOSIT_REFUSED`) ; `RESULT_INVALID` si le résultat n'est pas un objet JSON valide ou dépasse 64 Kio ; lorsque l'overlay rend des pièces, leur reprise peut aussi échouer en incident : `DEPOSIT_REFUSED` (pièce refusée par les contrôles de type, de contenu ou de scan), `DOSSIER_UNAVAILABLE` (variable `dossierId` présente mais UUID mal formé ou dossier inconnu — pour tout appel d'overlay —, ou variable absente alors que des pièces sont déposées), `PIECES_NOT_STORED` (échec de stockage ou d'écriture en base, compensation best-effort). Une entrée qui ne produit aucune valeur échoue avant tout appel.

**Réglage.** Avec le plafond par défaut (1 appel simultané par overlay), deux process qui appellent le même overlay au même instant font échouer l'un des jobs en `BUSY` : le moteur le rejoue, mais une rafale peut épuiser ses reprises. Relever `max-concurrent-per-overlay` (sous `max-concurrent`) selon la charge. Le compteur est tenu **par identifiant** et survit à un retrait suivi d'un rechargement : les appels encore en cours de l'ancien chargement comptent toujours, le plafond ne peut pas être contourné.

## Reprise des pièces déposées (D-OVERLAY-PIECES, §200)

**Déclenchement.** Les pièces ne sont reprises que si le résultat est un objet JSON dont le champ `ok` vaut exactement le booléen `true` et que la zone de transit contient au moins un dépôt. Un résultat `{"ok":false}` (ou dont `ok` n'est pas le booléen `true`) jette la zone de transit : aucune écriture, `<overlayResult>Ok` vaut faux. Un échec d'appel (`OverlayFailure`) ou un résultat invalide ne reprend rien. La reprise a lieu **avant** l'écriture des variables de résultat : un incident de reprise ne laisse ni variable ni pièce.

**Destination et forme.** Les pièces deviennent des éléments `ATTACHMENT` **non classés** (aucune métadonnée `pieceKey`, aucun type de pièce requis) du dossier désigné par la variable de processus réservée `dossierId` (même convention que les autres briques). Quand `dossierId` est présente, un UUID mal formé ou un dossier inconnu du tenant est l'incident fixe `DOSSIER_UNAVAILABLE` avant toute évaluation ou appel, même si l'overlay ne dépose aucune pièce ; l'absence de la variable reste tolérée pour un appel sans dépôt, mais des pièces sans dossier sont aussi `DOSSIER_UNAVAILABLE`. L'ajout se fait en contexte système (`AccessContext.system`) : il reste autorisé sur un dossier `CLOTURE` ou `ARCHIVE`, comme les autres écritures système, le blocage `blocksMutation()` ne visant que les contextes `User`/`External`. Chaque pièce porte :

| Champ de l'élément | Valeur |
|---|---|
| `type` | `ATTACHMENT` |
| `label` | nom complet du dépôt tel que déposé par l'overlay (ex. `text/note.txt`), au plus 200 caractères |
| `storageRef` | référence rendue par le port de stockage de l'instance (préfixée par le tenant) |
| `addedBy` | `system` |
| `workflowStepId` | identifiant de l'activité BPMN qui a appelé l'overlay |
| `metadata.filename` | dernier segment du nom du dépôt (nom de fichier téléchargé) |
| `metadata.contentType` | type de contenu déduit de l'extension |
| `metadata.sizeBytes` | taille du contenu en octets |
| `metadata.sha256` | empreinte SHA-256 hexadécimale minuscule du contenu |
| `metadata.overlayId`, `overlayActivity`, `overlayDeposit` | overlay appelé, activité BPMN, nom complet du dépôt |

**Contrôles, tous faits avant la première écriture.** Chaque dépôt doit avoir un contenu non vide (`EMPTY`), une extension connue (pdf, png, jpg/jpeg, docx, xlsx, pptx, txt, json) dont le type de contenu est autorisé par l'instance — liste des pièces jointes de `app.dossier.attachment` complétée par `app.overlays.extra-piece-content-types` (`application/json` par défaut, retirable ; `UNSUPPORTED_TYPE`), un contenu conforme au type déclaré selon `AttachmentContentSniffer` (`CONTENT_MISMATCH`), et un scan antivirus propre selon `AttachmentScanPort` (`SCAN_REJECTED`). La signature `application/json` exige un contenu non vide, sans octet NUL, dont le premier octet non blanc est `{` ou `[` : un binaire simplement renommé `.json` est refusé en `CONTENT_MISMATCH`, des métadonnées JSON valides sont acceptées. Une seule pièce refusée fait échouer toute la reprise avant toute écriture (`OverlayPieceRefusedException`) ; l'incident porte le code fixe `DEPOSIT_REFUSED` et ne recopie ni nom ni contenu de pièce.

**Tout ou rien — aucune ligne en base, objets en best-effort.** Les contrôles portent sur toutes les pièces avant le premier appel au stockage. Ensuite, pour chaque pièce, le contenu est stocké puis l'élément est ajouté au dossier dans la même transaction que le job Flowable. L'absence de ligne en base en cas d'échec est garantie par le rollback de la transaction. La purge des objets déjà stockés est une compensation **best-effort** : si une écriture échoue en cours de reprise (stockage ou base), chaque objet déjà écrit est supprimé au mieux, puis l'incident `PIECES_NOT_STORED` laisse le job rejouable ; un échec de suppression est ajouté en exception supprimée et journalisé avec la référence de stockage et l'identifiant dérivé de la pièce, sans nom ni contenu. Les adaptateurs de stockage enregistrent aussi une purge best-effort à l'annulation de la transaction (`StorageRollback`) : si une étape ultérieure du job ou le commit échoue après une reprise réussie, les objets stockés sont purgés au mieux et aucun élément ne reste ; un échec de purge y est journalisé avec la référence de stockage opaque. Un arrêt brutal de l'instance entre l'écriture d'un objet et le commit, ou un échec persistant de suppression, peut donc laisser un objet orphelin dans le stockage : pas de ramasse-miettes ni de réconciliation automatique des orphelins (point ouvert, hors périmètre #330). En base, jamais de ligne ni de doublon.

**Rejeu et unicité.** Chaque pièce reçoit un identifiant déterministe (UUID version 5, dérivé par SHA-256 avec le préfixe de domaine `myrmacta-overlay-piece-v1`) calculé sur le tenant, le dossier, l'instance de processus, l'exécution, l'activité, l'overlay et le nom du dépôt. La clé primaire de `dossier_element` rend cet identifiant unique. `AddDossierElementUseCaseImpl.addWithId` passe par une insertion explicite du port `DossierElementRepository.insert` (JPA `persist` + `flush`), qui refuse un identifiant déjà présent au lieu d'écraser. La reprise commence par un précontrôle sur l'identifiant : s'il existe, l'existant est rendu sans réécrire le stockage ni la base ; un appel direct à `addWithId` sur un identifiant déjà pris lève `DossierConflictException`. Les ajouts ordinaires et les mises à jour gardent `save`. Contrat :

- rejouer le **même appel** (même instance, même exécution, même activité, même nom de dépôt) ne crée jamais de doublon, même si le contenu redéposé a changé ; l'élément existant est conservé tel quel et les SHA ne sont pas comparés : si le nouveau contenu diffère, l'élément (et son objet) reste l'ancien alors que `overlayResult` décrit le nouveau résultat ;
- deux activités différentes, deux instances de processus, deux dossiers ou deux noms de dépôt différents avec le même contenu créent chacun leur pièce (le contenu n'est pas la clé d'unicité ; son empreinte SHA-256 est une métadonnée) ;
- une boucle qui rappelle la même activité dans la même exécution et redépose le même nom réutilise le même emplacement (pas de doublon) ; il n'y a pas de test Flowable dédié pour une boucle, un multi-instance (refusé au déploiement et à l'exécution par la brique) ou une migration d'instance ;
- deux jobs concurrents sur le même appel ne peuvent pas insérer deux fois grâce à la clé primaire et à l'insertion explicite : le précontrôle peut passer pour les deux, mais l'insertion en base refuse le perdant sans écraser la ligne gagnante ; le perdant échoue en `PIECES_NOT_STORED` et, rejoué, réutilise la pièce existante. La course est prouvée sur le port d'insertion avec PostgreSQL embarqué (`DossierElementInsertIT`, deux transactions concurrentes sur un même identifiant dérivé par `OverlayPieceId`, et refus réel d'un `addWithId` sur un identifiant existant sans écrasement).

**Incidents.** Message fixe `<activité>: overlay <id> failed: <CODE>`, sans nom, contenu de pièce ni UUID de dossier : `DEPOSIT_REFUSED`, `DOSSIER_UNAVAILABLE`, `PIECES_NOT_STORED`. Le job reste rejouable.

**Ce que la brique ne fait pas :** classifier les pièces (pas de `pieceKey`), notifier les participants (la notification `DOCUMENT_GENERATED` reste réservée à `PRODUCED_DOC`), comparer les SHA au rejeu, ni purger ou réconcilier un objet orphelin laissé par un arrêt brutal ou un échec persistant de suppression (point ouvert).

## Volet ZIP de démonstration et transport BPMN (issue #330)

Le volet ZIP/démo (overlay `zip-reader`, flavor `demonstration-zip`, écran et tests Rust/wasm) est spécifié dans [flavors/demonstration-zip/SPEC.md](../../flavors/demonstration-zip/SPEC.md), mis à jour par le même lot ; la présente spec ne décrit que le volet hôte Java.

**Plafonds réels du transport BPMN.** Dans le parcours de démonstration, `overlayInput="connectorResult.content"` et les appels `DOCS` (`STORE`/`RETRIEVE`) passent par `ExpressionEnginePort` (et la chaîne intermédiaire comprise) : `ExpressionLimits.DEFAULTS` plafonne l'entrée à 1 Mio et le résultat d'expression à 64 KiB. Le ZIP brut transporté par le BPMN de démo est donc plafonné à environ 48 Ko (chaîne base64 et sérialisation JSON comprises). La variable de démarrage déclarée `zipBase64` est en outre plafonnée à 4 000 caractères (`StartVariableDeclarations.MAX_VALUE_LENGTH`), et `DOCS` applique par défaut `max-content-size` = 5 242 880 octets. Les plafonds du manifeste zip-reader (12 Mio d'enveloppe, 8 Mio d'archive décodée, PDF 200 pages, DOCX `word/document.xml` seul) ne sont donc atteignables que par invocation directe runtime/ABI (`ZipReaderOverlayTest`), pas par le parcours BPMN de démonstration. Le transport d'un binaire volumineux par expression/variable est un point ouvert de la suite, hors périmètre #330.

**Limites d'extraction ZIP.** Côté PDF, les 200 pages sont contrôlées après parsing de l'arbre, et l'extraction se limite aux opérateurs littéraux `Tj`, `TJ`, `'`, `"` sans reconstruire `Differences`/`ToUnicode` ; côté DOCX, seul `word/document.xml` est lu (les `DOCTYPE` sont refusés), les images, en-têtes, pieds de page, notes et champs ne sont pas extraits. Détail et limites de preuve dans [flavors/demonstration-zip/SPEC.md](../../flavors/demonstration-zip/SPEC.md).

## `requires.overlays` : l'import vérifie les overlays d'une flavor (D-OVERLAY-REQUIRES)

Une flavor ([50](50-flavors-et-skills-de-conception.md)) déclare les overlays dont elle dépend ; le bundle de format 5 les porte dans son `manifest.json` :

```json
"requires": {"overlays": [{"id": "zip-reader", "version": ">=1.0.0 <2.0.0"}]}
```

- `id` : celui du manifeste de l'overlay ; `version` : un ou deux comparateurs (`>=`, `>`, `<=`, `<`, `=`) sur des `X.Y.Z`, sans `^`, `~`, `||` ni pré-version. 20 exigences au plus, sans doublon d'identifiant.
- Un bundle de format antérieur au 5 qui déclare des exigences est refusé ; sans exigence, rien ne change (format 3 ou 4, même empreinte).
- **Plan et application** (écran d'import, API) sont refusés **en entier** si un overlay requis n'est pas installé ou si sa version est hors de l'intervalle : 409, message qui liste chaque défaut, aucune écriture, aucune ligne de journal. Le droit d'administration est contrôlé d'abord.
- Un overlay révoqué, refusé à la vérification ou désactivé (`app.overlays.enabled=false`) n'est pas chargé : il est absent. Un overlay en pré-version ne satisfait jamais une exigence.
- Un intervalle qu'aucune version ne satisfait est refusé dès la lecture du bundle.
- Chaque `flowable:overlayId` littéral d'un BPMN du bundle doit être déclaré dans `requires.overlays`, sinon l'import est refusé de la même façon.
- Le canal MCP (`import_configuration`) accepte `requiredOverlays` ; avec lui le bundle est de format 5 et la garde est identique.

## Administration (D-OVERLAY-ADMIN)

API réservée à l'administrateur du tenant (BFF, CSRF) ; **aucune route ne reçoit de paquet** : on relit le répertoire de l'opérateur, on retire, on révoque. Les clés de confiance restent celles de la configuration.

| Route | Effet |
|---|---|
| `GET /api/overlays` | `enabled`, overlays chargés (manifeste, plafonds), clés et empreintes révoquées (configuration et base) |
| `POST /api/overlays/rescan` | charge les paquets nouveaux et valides ; `unchanged` : déjà chargés et identiques ; `removed` : dossier disparu ou paquet qui ne passe plus la vérification ; `rejected` : dossier → code. Un overlay chargé n'est jamais remplacé en place (`ALREADY_LOADED`) : pour mettre à jour, retirer puis relire |
| `DELETE /api/overlays/{id}` | retire de la mémoire (204, 404 si non chargé) ; **un rescan le recharge** si son paquet est resté : le retrait durable est la suppression du dossier ou la révocation |
| `POST /api/overlays/revocations` | `{"kind":"hash","value":"<sha256>"}` ou `{"kind":"key","value":"<id d'une clé de confiance>"}` : persistée (table `overlay_revocation`, ajout seulement), puis les overlays concernés sont retirés ; rend `unloaded` |

**Plusieurs nœuds** : la révocation persiste en base mais ne retire de la mémoire que le nœud qui la reçoit ; les autres la prennent au prochain rescan (`POST /api/overlays/rescan` sur chacun) ou redémarrage. Pour une révocation d'urgence, relancer le rescan sur chaque nœud. Un échec passager de lecture ou de chargement d'un paquet (`FILE_MISSING`, `FILE_UNREADABLE`, `LOAD_FAILED`) ne retire pas un overlay sain ; un refus de vérification (signature, révocation, empreinte…) le retire. Une révocation attend la fin d'un rescan en cours (compilation des modules).

Erreurs : 400 (message fixe, jamais la valeur saisie), 404, 409 (overlays désactivés), 503 (répertoire illisible : rien n'est retiré). Les révocations de la base s'ajoutent à `app.overlays.revoked-*` au chargement de démarrage comme à chaque rescan ; l'API n'en lève aucune. Chaque action est journalisée (`event=overlay_admin`, acteur, opération, nombre d'overlays touchés).

MCP : `list_overlays` (conception, lecture seule : id, version, description, plafonds d'un appel) pour savoir quels overlays une brique `call-overlay` et `requiredOverlays` peuvent référencer ; aucun outil d'écriture.

## Limites connues du lot 1

- **La mémoire de l'invité est du tas Java.** Le plafond d'un appel est respecté, mais `max-concurrent` × plafond de mémoire doit tenir dans le tas de la JVM de l'instance ; un `OutOfMemoryError` pendant un appel est converti en `MEMORY`, ce qui n'est pas une garantie.
- **`max-concurrent` × plafond de mémoire** : le budget d'instance borne toujours la somme ; le plafond par overlay (défaut 1) empêche un seul overlay de le prendre, il ne le relève pas.
- **Pic mémoire ~3 fois l'entrée : objectif de cadrage, non mesuré pour le ZIP et non garanti.** La copie dans l'invité et les copies des pièces motivent cette cible ; s'y ajoutent côté hôte les copies base64/JSON (chaîne intermédiaire du connecteur, sérialisation de l'expression) et le tas JVM. Dimensionner le plafond et le tas avec marge.
- **Pas de plafond de CPU** hors le délai : un appel qui calcule jusqu'à l'échéance occupe un cœur pendant ce temps.
- **Un appel hôte bloquant n'est pas interrompu** : l'API v1 n'en a pas (`put` copie en mémoire).
- Le chargement à chaud, le retrait et la révocation par l'administration sont décrits plus haut ; un overlay de même identifiant n'est jamais remplacé en place.
