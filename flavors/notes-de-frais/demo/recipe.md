# Recette

Avant : paramètres fournis, import fait (DMN publiée entre deux passages), gabarits activés, groupes peuplés, secret saisi, contrat `POST /expenses` créé, process publié,
application comptabilité (ou simulateur) joignable. Données : `demo/notes/petite.json` (30 EUR), `moyenne.json` (200 EUR), `grosse.json` (800 EUR).

1. **Petite note.** Créer le dossier avec `petite.json`. Attendu : aucune tâche, appel comptabilité, statut TRANSMISE, e-mail d'approbation dans la langue choisie.
2. **Note moyenne.** `moyenne.json` : statut EN_APPROBATION, tâche chez MANAGER. Réponse APPROUVER : TRANSMISE, e-mail d'approbation.
3. **Grosse note.** `grosse.json` : après le manager (APPROUVER), tâche chez DIRECTION_FINANCIERE ; APPROUVER : TRANSMISE.
4. **Refus.** REFUSER par le manager (ou la direction) : REFUSEE, e-mail de refus, aucun appel comptabilité.
5. **Délais.** Manager silencieux : au 5e jour ouvrable e-mail de rappel (la tâche reste) ; au 10e jour ouvrable tâche retirée, REFUSEE, e-mail de refus.
6. **Comptabilité en erreur** (statut 500) : ECHEC_COMPTABILITE. Application arrêtée : incident visible, rejouable depuis Admin → Incidents.
