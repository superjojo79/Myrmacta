# Traçabilité — issue #330, volet ZIP/flavor

## Exigences et preuves

| Exigence | Réalisation | Preuve |
|---|---|---|
| overlay Rust `zip-reader`, ABI hôte v1 | `src/test/overlay-fixtures/zip-reader/src/lib.rs` | `cargo test` |
| wasm versionné, aucun Rust requis en CI | `src/test/resources/overlay/zip-reader/zip-reader.wasm` | `ZipReaderOverlayTest` |
| bornes ZIP/JSON/XML/PDF/images/dépôts | constantes du module et [SPEC.md](SPEC.md) | tests Rust et Chicory |
| refus sans dépôt | préparation complète avant `env.put` | tests Rust et `assertRefusal` |
| chemin base64 du BPMN | `unpack_input`, `connectorResult.content` | `jsonBase64Envelope_isAcceptedForTheBpmnPath` |
| ZIP glissé, bombes, doublons, XXE | corpus déterministe `gen_corpus.py` | `corpus_pieges_refuses_sans_depot` et tests Java |
| limite d'entrée exacte | manifeste 12 Mio | `base64Input_isAcceptedAtTheConfiguredLimitAndRefusedOneByteAbove` |
| flavor format 5 et exigence d'overlay | `flavor.yaml`, BPMN `overlayId=zip-reader` | `FlavorBundleImportIT` |
| écran déclaratif | `bundle/ui/demonstration-zip/` | chargement `UI_APP` du test d'import, validateur de test |
| recette et limites | `demo/recipe.md`, `SPEC.md`, `README.md` | `python -I scripts/check_docs.py` |

## Rejouer les preuves

Depuis la racine du dépôt :

```powershell
Set-Location src/test/overlay-fixtures/zip-reader
& "$env:USERPROFILE\.cargo\bin\cargo.exe" test
& "$env:USERPROFILE\.cargo\bin\cargo.exe" build --release --target wasm32-unknown-unknown
Copy-Item target/wasm32-unknown-unknown/release/zipoverlay.wasm ../../resources/overlay/zip-reader/zip-reader.wasm -Force
Set-Location ../../../..
.\mvnw.cmd "-Dskip.frontend=true" "-Dtest=ZipReaderOverlayTest" test
.\mvnw.cmd "-Dskip.frontend=true" "-Dtest=FlavorBundleImportIT" test
python -I scripts/check_docs.py
```

Les chemins ci-dessus partent du crate. Si le crate est reconstruit, `overlay.json` doit être mis à
jour avec le SHA-256 du nouveau wasm avant signature.

## Hors périmètre de ce lot

- modification de `OverlayCallDelegate` et reprise des pièces côté Java ;
- modification de `docs/specs/51-overlays.md`, des décisions et du registre d'identifiants ;
- signature avec une clé de production et installation sur une instance réelle ;
- validation de documents réels et mise au point du renderer d'interface.