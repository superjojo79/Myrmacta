# Traçabilité règle → artefact

| Règle de la spec | Artefact |
|---|---|
| Données d'une arrivée (identité, date, fonction, profil, manager, service) | `dossier-types/ARRIVEE.json` |
| E-mail personnel jamais dans une notification ni un journal | champ `emailPersonnel` `sensitive` ; aucun gabarit de notification ; jamais cité dans un `connectorRequest` ni une formule |
| Matricule, compte, ticket rendus et jamais saisis | champs `managedByWorkflow` `matricule`, `idCompte`, `ticketPosteTravail` ; `fieldMappingTask` `mSirh`, `mIam`, `mItsm` |
| 1. RH encodent | création du dossier ARRIVEE (opération) ; groupe `RH` |
| 2. Manager valide, corrige ou refuse | `utManager` (`user-question:decisionManager`), `gwManager` |
| 2. Correction : retour RH puis manager | `stCorriger`, `utCorrection` (`dossier-fields`), retour à `stValidation` |
| 2. Refus : clos « refusé », aucun appel | `fRefus` → `stRefuse` (REFUSE, CANCELLED) → `clRefuse` |
| 3. SIRH crée la fiche, matricule conservé | `cSirh` (connecteur SIRH), `kSirh`, `mSirh` |
| 4. IAM crée le compte avec le matricule | `cIam` (corps `matricule`), `mIam` |
| 5. Profil sensible : validation IT et choix du groupe | `exProfil` (`profilSensible`), `gProfil`, `stIt`, `utIt` (`choixGroupeIT`), `gGroupe`, `cGrp` |
| 5. Profil standard : pas de validation IT | `fStd` contourne `utIt` |
| Règle : validation IT avant l'octroi | `utIt` précède `cGrp` |
| 6. ITSM reçoit la demande de poste | `cItsm`, `mItsm` |
| 7. Close « terminée » | `stTermine` (TERMINE, COMPLETED), `clTermine`, `finTerminee` |
| Exception : erreur d'application, réessayer ou abandonner | `kSirh`/`kIam`/`kGrp`/`kItsm` → `ko*` → `jKo`, `stInc`, `mInc`, `utInc` (`erreurTechnique`), `gInc`, `gReprise` |
| Abandon : défaire compte puis fiche, clos « abandonné » | `exCompte`, `cDelIam`, `exFiche`, `cDelSirh`, `stAbandonne` (ABANDONNE), `clAband` |
| Matricule alimente création de compte et suppressions | `cIam`, `cDelSirh` |
| Authentifications SIRH/ITSM clé d'API, IAM OAuth2 | `connectors/SIRH|ITSM|IAM.json` |
| Interface en français, anglais disponible | libellés FR dans `bundle/`, copies EN dans `i18n/en/` |
| Aucun document, aucun canal entrant | rien produit (pas de template, pas de connecteur déclencheur) |
