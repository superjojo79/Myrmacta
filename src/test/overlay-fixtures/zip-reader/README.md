# Overlay `zip-reader`

Overlay WebAssembly de démonstration pour l'issue #330. Il lit une archive ZIP bornée, contrôle les
noms et les tailles, extrait un texte simple de DOCX/PDF, décrit les images, puis dépose les sources et
les textes par l'API hôte v1. Il n'importe que `env.put` : aucun réseau, horloge ou aléa n'est fourni.

Le module est un artefact de test et de démonstration, pas un service d'extraction documentaire général.

## Fichiers

| Chemin | Rôle |
|---|---|
| `src/lib.rs` | contrôles, extraction, ABI et tests unitaires |
| `src/unicode_ranges.rs` | catégories Unicode Cc/Cf/Zl/Zp/Cn/Cs/Co générées depuis le JDK |
| `gen_unicode_ranges.java` | régénère la table de catégories, à lancer après changement de JDK |
| `gen_corpus.py` | génère le corpus déterministe avec la seule bibliothèque standard |
| `Cargo.toml`, `Cargo.lock` | dépendances verrouillées |
| `.cargo/config.toml` | cible wasm et options de construction |
| `target/wasm32-unknown-unknown/release/zipoverlay.wasm` | sortie de construction, non versionnée |
| `../../resources/overlay/zip-reader/zip-reader.wasm` | module versionné exécuté par les tests Java |
| `../../resources/overlay/zip-reader/overlay.json` | gabarit de manifeste non signé |
| `../../resources/overlay/zip-reader/corpus/` | archives et enveloppes de test |

## Construire et tester

Prérequis : Rust stable avec la cible `wasm32-unknown-unknown`. Sous PowerShell :

```powershell
Set-Location src/test/overlay-fixtures/zip-reader
python -I gen_corpus.py
java gen_unicode_ranges.java src/unicode_ranges.rs
& "$env:USERPROFILE\.cargo\bin\cargo.exe" test
& "$env:USERPROFILE\.cargo\bin\cargo.exe" build --release --target wasm32-unknown-unknown
Copy-Item target/wasm32-unknown-unknown/release/zipoverlay.wasm ../../resources/overlay/zip-reader/zip-reader.wasm -Force
Set-Location ../../../..
.\mvnw.cmd "-Dskip.frontend=true" "-Dtest=ZipReaderOverlayTest" test
```

Le binaire est construit hors CI et versionné : la CI Java n'a pas besoin de Rust. Le nom de sortie du
crate est `zipoverlay.wasm` ; le nom de ressource attendu par les tests est `zip-reader.wasm`.

Après toute reconstruction, recalculer le SHA-256 et mettre à jour `overlay.json` :

```powershell
(Get-FileHash -Algorithm SHA256 src/test/resources/overlay/zip-reader/zip-reader.wasm).Hash.ToLower()
```

## Corpus

`python -I gen_corpus.py` recrée les fichiers sous `src/test/resources/overlay/zip-reader/corpus/` et
leur `SHA256SUMS`. Les archives sont volontairement petites : les bombes utilisent des taux de
compression élevés ou des tailles déclarées mensongères : `bomb-lying.zip` annonce 1 024 octets pour
2 Mio réels. Le corpus couvre le ZIP valide, l'enveloppe base64, le zip-slip, les bombes déclarée et
mensongère, le trop-plein d'entrées, les doublons NFC/casse et de préfixe, les noms UTF-16/catégories
Unicode et les noms de texte générés, le DOCX vide/XXE/bombe, le PDF vide/UTF-16/NUL/Flate/pages, les
dimensions image et les types inattendus.

Les documents sont synthétiques. Ils ne constituent pas une preuve de qualité sur des documents de
production.

## ABI et résultat

Exports : `memory`, `alloc(i32)->i32`, `dealloc(i32,i32)`, `process(i32,i32)->i64`. Le résultat est
`(adresse << 32) | longueur`, un objet JSON d'au plus 64 Kio. Import unique :
`env.put(nom_ptr, nom_len, données_ptr, données_len)->i32`.

Entrée : ZIP brut commençant par `PK`, ou chaîne JSON base64 (chemin `connectorResult.content` du
BPMN). Succès : `{"ok":true,"parts":[...],"text":[...]}`. Refus métier :
`{"ok":false,"code":...,"message":...}`.

Pour chaque DOCX/PDF, la source est déposée et un texte `text/<nom>.txt` seulement s'il reste non vide
après normalisation. Les contrôles dont NUL sont remplacés par des espaces, sauf `\n`, `\r` et `\t` ;
`parts` signale alors `textExtracted=false` sans `textName`. Les noms de dépôt reproduisent
`OverlayNames`/`DepositNameSet` : longueurs en unités UTF-16, catégories Unicode du JDK, collisions
NFC/minuscules et préfixes fichier/dossier. Les noms sources et générés sont réservés avant lecture.

Les dépôts sont préparés en mémoire et ne sont émis qu'après validation complète et sérialisation du
résultat. Les règles et bornes complètes sont dans la SPEC de la flavor
`flavors/demonstration-zip/SPEC.md`.

## Paquet à installer

`overlay.json` est un gabarit : `signer` vaut `demo`, et aucun `overlay.sig` n'est fourni. Un opérateur
doit adapter `signer` à l'identifiant de sa clé de confiance, copier le module sous le nom
`overlay.wasm` dans un dossier `zip-reader`, puis signer avec `scripts/overlay-sign.sh`. Le manifeste
doit rester cohérent avec le SHA-256 du module. La procédure de confiance et de rotation est dans le
guide de déploiement du dépôt.

## Limites techniques

- PDF : seuls les opérateurs `Tj`, `TJ`, `'` et `"` sont lus, avec décodage des chaînes UTF-16 avec
  BOM. `Differences` et `ToUnicode` ne sont pas reconstitués ; les PDF qui en dépendent doivent passer
  par le repli docling.
- PDF : `/Count` est précontrôlé avant `get_pages()`, puis le nombre effectif de pages est recontrôlé
  si nécessaire. La limite est de 200 pages.
- Cette restriction d'extraction évite `extract_text_with_limit` de `lopdf` : sa table
  `Glyph::from_name` dépassait 500 Kio de corps de fonction et faisait refuser le module AOT
  (`FUNCTION_TOO_LARGE`).
- DOCX : seul `word/document.xml` est lu, sans mise en page, images, en-têtes, notes ou champs.
- `quality.readable` ne détecte ni troncature ni mauvais encodage.
- Le pic mémoire invité n'est pas exposé par le runtime et n'est pas mesuré. Les 128 Mio du manifeste
  sont un plafond, pas une allocation systématique ; l'objectif « ~3× l'entrée » de la spec 51 n'est
  pas un résultat mesuré pour ce module.
- Le plafond 12 Mio du manifeste et les 8 Mio de ZIP décodé concernent l'invocation directe. La démo
  BPMN est bornée par la variable de démarrage de 4 000 caractères, soit environ 3 Ko bruts.