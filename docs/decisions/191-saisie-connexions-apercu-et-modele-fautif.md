# §191 — Saisie conservée, connexions préremplies, aperçu et modèle de document fautif

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-24, l'auteur : corriger le second lot des défauts relevés à l'essai réel de l'assistant).**

- **Connexions entrantes.** L'assistant préremplit `processKey` et `dossierTypeCode` avec ceux du type, et dit que rien
  n'est créé tant que le type est inactif.
- **Saisie conservée entre onglets** pour le dossier, les étapes, les documents et les notifications. Des étapes non
  enregistrées bloquent la mise en service (elle publie la version enregistrée) et quitter l'assistant se confirme. Les
  connexions ne sont pas conservées : des secrets ne restent pas en mémoire au-delà de leur saisie.
- **Aperçu de document.** Les champs du type reçoivent des valeurs d'exemple, une valeur saisie l'emporte, et la raison
  d'un refus est affichée (le corps d'erreur d'un aperçu HTML ou PDF n'était pas lu).
- **Modèle fautif à l'exécution.** La complétion est refusée en 422 (au lieu de 500), tâche inchangée, avec la clé du
  modèle et l'expression en cause. Seuls les messages de notre évaluateur sont recopiés : un message de bibliothèque peut
  contenir des données ou le modèle entier ; la cause complète reste dans le journal. Le portail applicatif répond 422 sans
  détail.

**Limites.** Rien ne vérifie les variables d'un modèle avant l'exécution : une variable peut venir d'un formulaire ou du
processus, un refus à l'activation donnerait des faux positifs. Les valeurs d'exemple couvrent tous les champs : un champ
facultatif vide à l'exécution peut encore faire échouer le rendu, que l'aperçu n'annonce pas.

**Impacte** : `docs/specs/07-generation-documents.md`, `44-concepteur-parcours.md`, `docs/guides/GUIDE-UTILISATEUR.md`.

**Tests de référence** : `DocumentGenerationTaskTest`, `UiAppTaskWritesApiTest`, `setup.spec.ts`,
`TemplatePreviewPanel.spec.ts`, `documents.spec.ts`, E2E-SETUP-3.
