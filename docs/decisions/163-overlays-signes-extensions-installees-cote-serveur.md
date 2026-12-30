# §163 — Overlays signés : extensions installées côté serveur

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-08, l'auteur) : option B, avec la reformulation de la condition de §89.** Un premier lot WASM seul : pas
d'overlay Java, pas de composants d'écran. Réserves du spike reprises dans la conception : tout ou rien tenu par l'hôte (zone de
transit), plafond sur les flux décompressés des PDF (dans l'overlay ZIP, lot suivant), dimensions des images renvoyées pour les
miniatures, AOT obligatoire. Comportement livré : [spec 51](../specs/51-overlays.md) ; dernier lot et clôture de la feature : [§197](197-overlays-installables-par-un-operateur.md).

**Énoncé.** Une flavor ne dépasse pas ce que BPMN, DMN, templates, JSONata borné et un service externe derrière un connecteur
http-rest (§158) expriment. Un *overlay* lèverait ce plafond par du code signé, installé par un administrateur. L'orientation
du 2026-12-07 (issue #200) retient le WebAssembly, confiné, plutôt que le jar Java. Ce point cadre la décision ; il ne la prend
pas, et ne livre pas de code.

**Précédent à respecter : §89 (LC6, D-SCRIPT-GO = NON).** Le lot « scripts » a été refusé faute de cas que LC2 et un connecteur
Java ne couvrent pas, avec une condition de réouverture : *un cas réel documenté hors de portée de LC2 et d'un connecteur Java au
classpath*. Un overlay WASM est le même moteur d'exécution que LC6 avec un contrat plus large. Sans cas réel, la décision
cohérente est de ne pas le lancer ; l'issue #200 n'en cite aucun.

**Ce que le spike établit** (Chicory 1.7.5) :

- Une boucle infinie est interrompue par `Thread.interrupt()` en moins d'une milliseconde, en interprété comme en AOT, et
  l'instance reste utilisable.
- La mémoire se borne par `withMemoryLimits`, **mais** un module qui déclare 4 Gio d'initial fait un `OutOfMemoryError` à
  l'instanciation si l'on n'a pas mis de limite, et la limite écrase la déclaration en silence : l'import doit refuser un module
  dont la mémoire déclarée dépasse le plafond, avant d'instancier.
- Le confinement tient : un import non fourni fait échouer l'instanciation ; octets hostiles : `MalformedException` seulement ;
  pile bornée.
- Performance : l'interprété est environ 100 fois plus lent que l'AOT (`fib(32)` : 1,5 s contre 15 ms), mais suffit à des
  fonctions courtes ; l'AOT coûte 160 ms à l'instanciation.
- Pas de fuite de classes : 1 000 chargements en AOT d'exécution (même module, 8 modules, 1 000 hashes distincts, API
  `compile(WasmModule)`) laissent le Metaspace à 6,6 Mo après GC ; chaque compilation a son `ClassLoader`, déchargé dès que
  l'instance est libérée. Un contrôle qui garde les instances montre la rétention, la mesure est donc sensible. Limite : modules
  minuscules, un seul fil.
- **Non vérifié** : QuickJS en WASM (donc le JavaScript comme langage d'overlay), la charge concurrente, les appels hôte
  bloquants, JDK 25.

**Constats critiques sur l'orientation du 2026-12-07.**

1. *La signature n'est pas un confinement.* Elle dit qui assume ; seul le WASM limite ce que le code fait. Un overlay Java,
   même « en exception », rend tout le périmètre non confiné : clé de chiffrement des secrets, base du tenant, réseau. Un
   seul overlay Java annule l'argument de sécurité du reste. Recommandation : pas d'overlay Java ; ce qui exige une
   bibliothèque Java entre dans Myrmacta par un connecteur du dépôt, revu comme le reste.
2. *« Le PostgreSQL est partagé entre tenants » ne pose pas le problème annoncé.* Une instance par tenant (n° 13) : le magasin de
   confiance et les overlays sont par instance. Un overlay WASM n'a d'ailleurs aucun accès SQL ; le risque cité ne concerne que
   l'overlay Java.
3. *L'API hôte est la vraie dette.* Le WASM n'enlève pas l'engagement de compatibilité : l'ensemble des fonctions hôtes devient un
   contrat public versionné. La première version doit être minimale (contexte en lecture, résultat, rien d'autre) et refuser par
   défaut tout ce qui n'est pas listé.
4. *Les composants d'écran sont un autre sujet.* Du JavaScript dans la session de l'utilisateur relève d'un modèle de menace
   différent (iframe, CSP) ; à ne pas lier au premier lot.
5. *`requires.overlays` dans la flavor est cohérent* avec « la flavor reste de la donnée » et peut précéder l'overlay : l'import
   vérifierait une dépendance déclarée, avec le même mécanisme que `requires` pour les connecteurs.

**Cas d'usage de démonstration (validé par l'auteur le 2026-12-08) : lot de ZIP non fiables.** Un lot de ZIP (un Word, un JSON de
métadonnées, des images, parfois un PDF texte) est déposé par le connecteur FS. Un overlay WASM, fonction pure sans réseau ni disque,
extrait le ZIP (zip-slip, bombes), lit les EXIF et extrait le texte du DOCX (sans XXE) et des PDF texte avec un indicateur de
qualité ; il dépose les pièces dans un espace de travail de l'hôte et ne renvoie que des références. Restent hors de l'overlay : la
validation du JSON de métadonnées (JSON Schema, hôte), le choix entre créer un dossier et compléter un dossier existant (DMN) et le
repli vers docling, déployé chez le client et piloté par BPMN et DMN par http-rest (jamais pour un document sensible). Détail,
mesures sur 16 ZIP et limites : ci-dessous, « Mesures du prototype ZIP ».

- Ce que le spike établit : zip-slip, bombes ZIP (y compris aux en-têtes mensongers), DOCX piégé (XXE, XML de 30 Mo), EXIF, PDF
  texte et page image sont traités ou rejetés comme prévu, en 70 à 650 ms par ZIP de 3 à 5 Mo en AOT (59 s en interprété :
  inutilisable). Module de 573 Ko.
- Ce qu'il infirme ou ne prouve pas : (1) le tout ou rien doit être tenu par l'hôte (zone de transit), l'overlay avait déposé des
  pièces avant de rejeter ; (2) la bombe de décompression d'image n'existe pas ici, l'overlay ne décode aucun pixel : le risque passe
  aux miniatures de l'hôte ; (3) un PDF à flux Flate de 300 Mo est accepté, seul le délai l'arrête ; (4) l'indicateur de qualité ne
  voit pas une troncature ; (5) aucun PDF ni DOCX réel n'a été essayé ; (6) pic mémoire d'environ 3 fois l'entrée.
- **Pourquoi un overlay plutôt qu'un connecteur Java** : pas la capacité (`ZipFile`, `metadata-extractor` et PDFBox le feraient en
  moins de code) mais l'isolation d'analyseurs de formats non fiables, avec un plafond de mémoire et un délai par appel que la JVM
  ne donne pas à un seul traitement. L'argument tient surtout pour les PDF ; pour ZIP et EXIF, Java suffirait avec les mêmes bornes.
  Ce cas remplit donc la condition de §89 reformulée ainsi (proposition, à valider) : *hors de portée de LC2 et d'un service
  externe, pour une raison de propriété du code, de sortie des données ou d'isolation d'un analyseur non fiable*.

**Options pour l'auteur.**

- **A** — ne pas lancer d'overlay tant qu'aucun cas réel ne remplit la condition de §89. Le cas ZIP ci-dessus est un cas de
  démonstration, pas un besoin client : il ne la remplit qu'avec la reformulation proposée.
- **B (recommandée depuis le cas ZIP, si la reformulation est acceptée)** — lancer un premier lot WASM seul (pas de Java, pas d'écran) : API hôte v1 minimale, vérification de signature par clé
  publique épinglée par instance, plafonds de mémoire, de temps et de pile, refus des modules déclarant trop de mémoire, un seul
  point d'extension (fonction JSONata ou tâche de service). Prérequis : spike QuickJS et AOT (lot 1), puis revue de sécurité
  indépendante.
- **C** — l'orientation du 2026-12-07 en entier (WASM + Java + écrans). Non recommandée : trois surfaces, dont une non confinée.

**Questions que cette décision ne tranche pas** (à l'auteur) : qui signe ; révocation (liste de clés refusées par instance) ;
licence des overlays tiers au regard de la licence de Myrmacta (§118).

**Impacte (si B ou C) :** nouvelle spec 51, `pom.xml` (dépendances Chicory), allowlist BPMN, import de flavor (`requires.overlays`),
MCP et skills de conception, `LICENSING.md`.

**Lot 2 — point d'extension BPMN (D-OVERLAY-BPMN).** Le seul point d'extension du premier lot est une brique BPMN, `call-overlay`
(`${overlayCallTask}`), pas une fonction JSONata. Choix, sans option laissée à l'auteur :

- *Attributs littéraux seulement* : l'overlay, l'entrée et la variable de résultat sont écrits dans le BPMN ; une variable de process
  (posable à une complétion de tâche) ne choisit jamais l'overlay ni son entrée.
- *Entrée = expression bornée* (même langage et même contexte que « Évaluer une expression » : champs sensibles exclus). L'overlay
  ne reçoit donc que ce que le concepteur du process a décidé de lui donner.
- *Toujours asynchrone, jamais multi-instance* (parseur et exécution) : un appel dure jusqu'au délai de l'overlay et ne tient pas dans
  la transaction d'une complétion de tâche ; un refus de simultanéité (`BUSY`) devient un incident rejouable.
- *Résultat = objet JSON borné à 64 Kio*, relu strictement, posé en texte ; `<nom>Ok` est vrai si et seulement si `ok` vaut `true`. Un
  refus métier de l'overlay est un résultat qu'une passerelle lit ; un échec d'appel (code de `OverlayFailure`) est un incident.
- *Pièces déposées : non reprises.* Cette brique n'a pas de destination pour elles ; un appel qui en rend échoue plutôt que de les
  perdre en silence. La zone de transit validée, le dédoublonnage et l'archivage (lot « ZIP ») précisent leur destination.
- *Plafond de simultanéité par overlay* (`app.overlays.max-concurrent-per-overlay`, 1 par défaut) en plus du budget d'instance : un
  overlay lent ne prend pas tout le budget.
- *Noms de dépôt* : un nom qui passe sous un fichier déjà déposé (`a` puis `a/b`) ou prend le nom d'un dossier implicite (`a/b` puis
  `a`) est refusé, comme un doublon.
- *Non fait ici* : vérifier à l'import qu'un overlay existe (fait au lot 4a, ci-dessous) ; l'appel d'un overlay absent échoue à
  l'exécution (`NOT_LOADED`).

**Lot 4a — `requires.overlays` à l'import (D-OVERLAY-REQUIRES).** Une flavor déclare les overlays dont elle dépend ; l'import le vérifie.
Choix, sans option laissée à l'auteur :

- *Où.* Dans le `manifest.json` du bundle (`requires.overlays`, liste de `{id, version}`), et dans `flavor.yaml` (`requires.overlays`,
  même forme) que le packaging recopie. Le bundle est la seule chose que l'import voit.
- *Format 5.* Un bundle de format antérieur qui déclare des exigences est **refusé**, jamais lu en les ignorant : une instance
  qui ne connaît pas le format 5 refuse déjà le bundle, au lieu de l'importer sans vérifier. L'export continue d'écrire 3 ou 4 : il
  ne sait pas ce qu'une flavor exige.
- *Intervalle.* Un ou deux comparateurs (`>=`, `>`, `<=`, `<`, `=`) sur des versions `X.Y.Z`, par exemple `>=1.2.0 <2.0.0`. Pas
  de `^`, de `~`, de `||`, ni de pré-version. Un overlay installé en pré-version ne satisfait **jamais** une exigence.
- *Refus net.* Le plan comme l'application échouent en entier (HTTP 409 côté API d'administration), avant toute lecture du bundle
  par le reste de l'import et avant toute écriture ni entrée de journal ; le message liste tous les overlays en défaut (identifiant et
  intervalle déclarés par le bundle, version installée). Le droit d'administration est contrôlé **avant** : un non-administrateur
  n'apprend pas ce qui est installé.
- *« Pas de confiance » = « absent ».* Le runtime ne charge qu'un paquet dont la signature vient d'une clé de confiance non révoquée
  et dont l'empreinte n'est pas révoquée ; un overlay révoqué, refusé ou désactivé est donc simplement absent de l'instance. Pas de
  second état « présent mais non fiable » à vérifier.
- *Empreinte.* Les exigences entrent dans l'empreinte du bundle (la garde « le bundle appliqué est celui qui a été planifié » les
  couvre) ; sans exigence, l'empreinte d'un bundle déjà journalisé ne change pas.
- *Cohérence BPMN.* Chaque `flowable:overlayId` littéral d'un BPMN du bundle doit figurer dans `requires.overlays` : sinon le plan
  et l'application sont refusés (même 409, même message groupé). Lecture StAX sans DTD ; un document illisible ne donne aucune
  référence (sa validation le bloque ailleurs, et l'exécution refuse de toute façon un overlay absent, `NOT_LOADED`).
- *Canal MCP.* `import_configuration` accepte `requiredOverlays` (`[{id, version}]`) ; avec lui le bundle est de format 5, et la garde
  est la même qu'à l'écran d'administration. Sans lui, un BPMN qui appelle un overlay est refusé.
- *Intervalle contradictoire.* Un intervalle qu'aucune version ne satisfait (`>=2.0.0 <1.0.0`, `>1.0.0 <1.0.1`) est refusé à la
  lecture du bundle, pas seulement à l'import.

**Lot 4b — administration des overlays (D-OVERLAY-ADMIN).** Choix de l'auteur (2026-12-21, carte) : relire le répertoire, retirer,
révoquer en base ; **pas** de dépôt de paquet par HTTP. Choix, sans option laissée à l'auteur :

- *Aucun octet de paquet ne vient d'une requête.* Les paquets restent ceux du répertoire de l'opérateur et la seule barrière reste la
  signature par une clé de la configuration. L'API ne reçoit que des identifiants et des empreintes ; elle ne pose jamais de clé de
  confiance (« jamais par une requête », D-OVERLAY-TRUST).
- *Rescan* : charge les paquets nouveaux et valides, rapporte « inchangé » un overlay déjà chargé de même manifeste, **retire** celui dont le
  dossier a disparu ou qui ne passe plus la vérification (révoqué), ne remplace **jamais** en place (un même identifiant, un autre manifeste :
  `ALREADY_LOADED`, l'ancien reste). Une mise à jour = retrait puis rescan. Un répertoire illisible ne retire rien (erreur 503).
- *Retrait* (`DELETE /api/overlays/{id}`) : en mémoire seulement ; un rescan recharge un paquet resté dans le répertoire. Le retrait durable est
  la suppression du dossier, ou la révocation. Les appels en cours vont à leur terme ; le plafond de simultanéité d'un identifiant survit au
  retrait (pas de second créneau par rechargement).
- *Révocation* (`POST /api/overlays/revocations`, `kind` = `hash` ou `key`) : ajout seulement, persistée (table `overlay_revocation`) **avant** de
  retirer de la mémoire ; elle s'ajoute aux listes `app.overlays.revoked-*`, que l'API ne modifie pas. Une clé révoquée doit être une clé de
  confiance de l'instance. Lever une révocation de la base se fait en base, à la main, jamais par l'API.
- *Chargement* : fait une fois les singletons créés (la base est prête), avec les révocations de la base ; un échec de lecture des révocations refuse
  le démarrage (échec fermé).
- *Désactivé* (`app.overlays.enabled=false`) : lecture vide, toute écriture 409.
- *MCP* : `list_overlays`, conception, lecture seule, sans signataire ni empreinte. Pas d'outil d'écriture : une instruction injectée dans des
  données ne doit pas pouvoir installer ni révoquer.
- *Non fait* : contrat publié par overlay (entrées, sorties, configuration) lu par le MCP et l'outillage : il faut une zone `contract` **signée**
  dans le manifeste, donc une évolution du format de paquet (point à trancher) ; écran d'administration (l'API suffit à ce stade).

**Mesures du prototype ZIP** (conservées à la clôture de #200, [§197](197-overlays-installables-par-un-operateur.md) ;
le dossier du spike `docs/ai/2026-12-08-overlays-spike/` et le document de travail ont été supprimés — lien permanent
pour l'issue [#330](https://github.com/superjojo79/Myrmacta/issues/330) :
[dossier du spike](https://github.com/superjojo79/Myrmacta/tree/7fc7a43bc0e14bca8c3c7962f841917f572cd72d/docs/ai/2026-12-08-overlays-spike)
et [document de travail](https://github.com/superjojo79/Myrmacta/blob/7fc7a43bc0e14bca8c3c7962f841917f572cd72d/docs/ai/2026-12-08-overlays.md)
au commit `7fc7a43b` ; module Rust `--release` LTO de 573 Ko, dépendances `zip`, `kamadak-exif`, `quick-xml`, `lopdf` ;
Chicory 1.7.5 AOT, JDK 21, 16 ZIP : 3 valides et 13 piégés — utile si le lot #330 est repris) :

| Entrée | Résultat |
|---|---|
| Compilation AOT | 0,75 à 1,15 s une fois par module ; instances ensuite à ~1 ms |
| ZIP valide, 3 photos (5 Mo) + DOCX | 135 ms à chaud (647 ms au premier appel), 14 Mio de mémoire invité, soit environ 3 fois l'entrée |
| ZIP valide, PDF texte + photo de 3,3 Mo | 72 ms à chaud, 12 Mio |
| Interprété (sans AOT), mêmes ZIP | 3 à 5 s : inutilisable pour cet usage |
| Zip-slip (`../x`, `/etc/x`, `..\x`, `C:/x`) | refusés (`ZIP_SLIP`), 1 à 2 ms, avant tout dépôt |
| Bombe ZIP (90 Mo de zéros) | refusée sur la taille déclarée, 4 ms |
| Bombe ZIP aux en-têtes mensongers (200 Mo déclarés à 1 Ko) | refusée par la borne d'octets lus (`ZIP_BOMB`), 470 ms, 130 Mio de pic ; avec un plafond mémoire de 16 Mio, erreur propre, sans trappe |
| 250 entrées | refusées (`ZIP_TOO_MANY`) |
| DOCX `document.xml` de 30 Mo, DOCTYPE/XXE | refusés (`DOCX_BOMB`, `DOCX_XXE`) |
| Type non prévu (`.exe`), pas de JSON, octets aléatoires | refusés |
| PDF à arbre de pages cyclique | 0 page, pas de boucle |
| PDF à flux Flate de 300 Mo (306 Ko) | accepté : 1,6 s (plafond 64 Mio) à 5,6 s (256 Mio) ; `lopdf` tronque en silence ; interrompu proprement par le délai (`TIMEOUT` à 800 ms) |
| EXIF (marque, modèle, date, orientation, GPS) | lus ; la position n'est jamais copiée dans le résultat, seulement `gps: true` |
| PDF sans texte (page image) | `chars: 0`, `emptyPages: 1` : détecté pour le repli |

Limites mesurées (valables pour un futur lot, pas pour le socle livré) : le tout ou rien n'est pas tenu par l'overlay
seul (zone de transit hôte nécessaire) ; aucune bombe de décompression d'image (aucun pixel décodé — le risque passe
aux miniatures, qui doivent refuser sur les dimensions lues dans l'en-tête, jamais les EXIF forgeables) ; la borne
d'octets lus et le délai protègent plus que le plafond mémoire ; un indicateur de qualité ne détecte pas une troncature
(`chars: 3`, `readable: 1.0` sur le PDF piégé) ; seuls des PDF et DOCX synthétiques, jamais réels ; pic mémoire d'environ
3 fois l'entrée (copies), donc un plafond mémoire supérieur à 300 Mio pour une borne de 96 Mo décompressés ; l'argument
overlay contre un connecteur Java est l'isolation d'analyseurs non fiables (plafond mémoire et délai par appel), pas la
capacité — il tient surtout pour les PDF.
