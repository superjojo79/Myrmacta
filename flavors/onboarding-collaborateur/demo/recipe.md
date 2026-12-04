# Recette

Préalable manuel : tous les `manual-steps` de `flavor.yaml` faits ; SIRH/IAM/ITSM (ou un simulateur HTTP) joignables ; import à blanc propre.

1. **Standard** (`arrivee-standard.json`) : créer le dossier (RH), démarrer le workflow. Attendu : statut VALIDATION_MANAGER, tâche chez MANAGERS.
   Manager : Valider. Attendu : matricule, identifiantCompte, ticketPoste renseignés, aucune tâche IT, statut TERMINEE.
2. **Développeur** (`arrivee-developpeur.json`) : après validation, statut VALIDATION_IT, tâche chez IT. Choisir DEVELOPPEURS. Attendu : groupeAcces = DEVELOPPEURS, puis ticket, TERMINEE.
3. **Refus** : manager choisit Refuser. Attendu : REFUSEE, aucun appel SIRH/IAM/ITSM.
4. **Correction** : manager choisit Corriger, RH renvoie ; retour à la validation manager.
5. **Erreur IAM** : couper l'IAM, valider. Attendu : tâche IT « Réessayer ou abandonner ». Choisir Abandonner : DELETE du compte (si créé) puis de la fiche SIRH, statut ABANDONNEE.
