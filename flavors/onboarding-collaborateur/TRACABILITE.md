# Traçabilité règle -> artefact

| Règle de la spec | Artefact |
|---|---|
| Données d'une arrivée (identité, date, fonction, profil, manager, service) | dossier-types/ARRIVEE.json |
| E-mail personnel donnée personnelle, absent des notifications/journaux | champ `emailPersonnel` `sensitive` ; aucune notification, aucun template |
| Matricule / compte / ticket rendus par les applications, jamais saisis | champs `managedByWorkflow` (matricule, identifiantCompte, ticketPoste) |
| 1. RH encodent | start event (formulaire du type) + groupe RH |
| 2. Manager valide / corrige / refuse | task-question-schemas/decision-manager.json, BPMN `t_mgr`, `gw_mgr` |
| Correction -> RH -> retour manager | correction-rh.json, `t_corr` -> `st_mgr` |
| Refus : close « refusée », aucun appel | `st_ref` (REFUSEE) -> `end_ref` ; les appels sont après `gw_mgr` |
| 3. SIRH crée la fiche, matricule conservé | connectors/sirh.json, `c_sirh` (saveFields matricule) |
| 4. IAM crée le compte avec le matricule | connectors/iam.json, `c_iam` |
| 5. Profil sensible : validation IT + choix du groupe | `e_sens`, `gw_sens`, `t_it`, choix-groupe-acces.json, `c_grp` |
| Profil standard : pas de validation IT | branche par défaut de `gw_sens` |
| 6. ITSM demande poste de travail | connectors/itsm.json, `c_itsm` |
| 7. Close « terminée » | `st_ok` -> `end_ok` ; workflow-configs (TERMINEE) |
| Erreur applicative : réessayer ou abandonner (IT) | boundary `err_*`, reessayer-abandonner.json, `gw_err`, `gw_retry` |
| Abandon : défaire IAM puis SIRH, close « abandonnée » | `gw_c1`, `c_del_iam`, `gw_c2`, `c_del_sirh`, `st_abort` |
| Acteurs RH / Manager / IT | user-groups/rh, managers, it |
| Interface FR/EN | libellés `fr`/`en` dans chaque artefact |
| Auth SIRH/ITSM clé d'API ; IAM OAuth2 client credentials | config des connecteurs (secrets hors flavor) |
| Aucun document, aucun canal entrant | aucun template, aucun déclencheur |
