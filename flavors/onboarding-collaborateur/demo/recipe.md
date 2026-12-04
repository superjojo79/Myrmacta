# Recette

Avant : paramètres fournis, import fait (deux fois si besoin), groupes peuplés, secrets saisis, contrats d'opération créés, process publié,
applications SIRH/IAM/ITSM (ou simulateurs) joignables. Données : `demo/arrivees/standard.json`, `developpeur.json`.

1. **Standard.** Un membre RH crée un dossier ARRIVEE avec `standard.json`. Attendu : statut EN_VALIDATION, tâche chez MANAGER.
   Le manager répond VALIDER. Attendu : matricule, idCompte, ticketPosteTravail renseignés, aucune tâche IT, statut TERMINE, dossier CLOTURE.
2. **Développeur.** Idem avec `developpeur.json`. Après VALIDER : matricule et idCompte renseignés, statut VALIDATION_IT, tâche chez IT.
   L'IT choisit DEVELOPPEURS. Attendu : groupe accordé, ticket renseigné, TERMINE.
3. **Refus.** Manager répond REFUSER. Attendu : REFUSE, CLOTURE, aucun appel aux applications.
4. **Correction.** Manager répond CORRIGER : A_CORRIGER, tâche RH ; après correction retour EN_VALIDATION chez le manager.
5. **Erreur.** IAM arrêté (ou en erreur) après VALIDER. Attendu : EN_INCIDENT, champ incident « Échec : IAM », tâche IT. Choisir ABANDONNER :
   fiche SIRH supprimée (pas de compte à supprimer), statut ABANDONNE, CLOTURE. Variante : REESSAYER après remise en service de l'IAM : le parcours reprend à l'IAM.
