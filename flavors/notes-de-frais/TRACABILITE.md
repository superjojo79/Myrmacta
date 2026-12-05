# Traçabilité règle → artefact

| Règle de la spec | Artefact |
|---|---|
| Données de la note | `dossier-types/NOTE_FRAIS.json` |
| 1. Barème 50 / 500 | `dmn/baremeNoteFrais.dmn` (sortie `circuit`), `exMontant`, `bareme`, `gCircuit`, `gNiveau` |
| 2. Décision, refus à tout niveau | `utManager`, `utDirection` (`user-question:decisionNote`), `gManager`, `gDirection` → `stRefusee` |
| 3. Rappel au 5e jour, refus au 10e (jours ouvrables) | `echeance` (`delaiJours=10`, `rappelJours=5`, `OUVRABLE`), minuteurs `rappel` et `echu`, `calendar/tenant.json` |
| 4. Comptabilité, erreur, panne | `cCompta` (asynchrone : incident rejouable), `kCompta`, `gCompta`, `stEchec` |
| 5. E-mails FR et EN | `notification-templates/*`, `exLangue` (variable `langue`), `mailRappel`, `mailRefus`, `mailAccord` |
| 6. Statuts visibles | `workflow-configs/noteFrais.json`, `stApprobation`, `stRefusee`, `stTransmise`, `stEchec` |
