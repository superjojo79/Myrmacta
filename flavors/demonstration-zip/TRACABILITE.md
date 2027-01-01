# Traçabilité — issue #330, volet ZIP/flavor

## Exigences et preuves

| Exigence | Réalisation | Preuve |
|---|---|---|
| overlay Rust `zip-reader`, ABI hôte v1 | `src/test/overlay-fixtures/zip-reader/src/lib.rs` | `cargo test` |
| wasm versionné, aucun Rust requis en CI | `src/test/resources/overlay/zip-reader/zip-reader.wasm` | `ZipReaderOverlayTest` |
| bornes ZIP/JSON/XML/PDF/images/dépôts | constantes du module et [SPEC.md](SPEC.md) | tests Rust et Chicory |
| refus sans dépôt | préparation complète avant `env.put` | tests Rust et `assertRefusal` |
| texte vide ou contrôles/NUL non déposés | `normalize_extracted_text`, textes conditionnels | `corpus_textes_vides_et_controles_respectent_le_contrat_hote`, `emptyExtractedText_isNotDeposited`, `utf16PdfText_isNormalizedWithoutNulBeforeDeposit` |
| parité `OverlayNames` / `DepositNameSet` | UTF-16, catégories JDK, NFC/minuscules, préfixes, noms générés réservés | `noms_unicode_et_longueurs_utf16_suivent_l_hote`, `noms_fichier_dossier_et_texte_genere_ne_collisent_pas`, `depositNames_followHostUtf16UnicodeAndPrefixRules` |
| bombe à taille réelle différente | `read_entry_capped` compare octets lus et `entry.size()` | `taille_reelle_differente_de_la_taille_declaree_refusee`, `declaredAndLyingBombs_areRefusedByBusinessRulesNotTimeout` |
| PDF borné avant lecture des pages | `/Count` précontrôlé, puis nombre effectif | `pdf_count_excessif_est_refuse_avant_l_arbre_des_pages`, `pdfDeclaredPageCount_isRefusedBeforePageTreeReading` |
| chemin base64 du BPMN | `unpack_input`, `connectorResult.content` | `jsonBase64Envelope_isAcceptedForTheBpmnPath` |
| limites transport honnêtes | variable de démarrage ≤ 4 000 caractères ; plafonds directs distincts | [README.md](README.md), [SPEC.md](SPEC.md), recette |
| déclaration `zipBase64` au démarrage | `<flowable:startVariable … required="true"/>` sur le processus | `demonstrationZip_declaresTheBase64PayloadAsARequiredStartVariable` via `BpmnParserPort` |
| reprise des dépôts en `ATTACHMENT` non classés via `dossierId` | volet hôte #330 | `DemonstrationZipFlowIT`, tests du volet hôte |
| IT de bout en bout BPMN + wasm + `DOCS` + base | `DemonstrationZipFlowIT` | circuits `STANDARD`, `SENSIBLE`, refus `ZIP_SLIP`, jobs, stockage et sept pièces |
| statut non initial conservé à la clôture du processus | `CompleteWorkflowLinkUseCaseImpl` | `aStatusPosedDuringTheProcessIsKeptWhenTheLinkIsClosed`, circuit `SENSIBLE` |
| ZIP glissé, bombes, doublons, XXE, noms et types | corpus déterministe `gen_corpus.py` | `corpus_pieges_refuses_sans_depot` et tests Java |
| limite d'entrée exacte | manifeste 12 Mio | `base64Input_isAcceptedAtTheConfiguredLimitAndRefusedOneByteAbove` |
| flavor format 5 et exigence d'overlay | `flavor.yaml`, BPMN `overlayId=zip-reader` | `FlavorBundleImportIT` |
| écran déclaratif | `bundle/ui/demonstration-zip/` | chargement `UI_APP` du test d'import, validateur de test |
| recette et limites | `demo/recipe.md`, `SPEC.md`, `README.md` | `python -I scripts/check_docs.py` |

`FlavorBundleImportIT` n'a pas été affaibli : une méthode y vérifie seulement la déclaration de
démarrage avec le parseur réel, en plus des trois tests d'import existants.

## Rejouer les preuves

Depuis la racine du dépôt :

```powershell
Set-Location src/test/overlay-fixtures/zip-reader
python -I gen_corpus.py
& "$env:USERPROFILE\.cargo\bin\cargo.exe" test
& "$env:USERPROFILE\.cargo\bin\cargo.exe" build --release --target wasm32-unknown-unknown
Copy-Item target/wasm32-unknown-unknown/release/zipoverlay.wasm ../../resources/overlay/zip-reader/zip-reader.wasm -Force
Set-Location ../../../..
.\mvnw.cmd "-Dskip.frontend=true" "-Dtest=ZipReaderOverlayTest,FlavorBundleImportIT,DemonstrationZipFlowIT,CompleteWorkflowLinkUseCaseImplTest" test
python -I scripts/check_docs.py
```

Les chemins ci-dessus partent du crate. Si le crate ou le JDK change, régénérer le corpus, la table
Unicode (`java gen_unicode_ranges.java src/unicode_ranges.rs`), le wasm et le SHA-256 de
`overlay.json` avant signature :

```powershell
(Get-FileHash -Algorithm SHA256 src/test/resources/overlay/zip-reader/zip-reader.wasm).Hash.ToLowerInvariant()
```

## Hors périmètre de ce lot

- modification du volet hôte autre que le correctif ciblé de clôture des liens qui écrasait un statut
  non initial (`A_VERIFIER`) ;
- modification de `docs/specs/51-overlays.md`, des décisions et du registre d'identifiants ;
- signature avec une clé de production et installation sur une instance réelle ;
- validation de documents réels et mise au point du renderer d'interface ;
- mesure du pic mémoire invité, que le runtime n'expose pas.