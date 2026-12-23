# Variables disponibles dans les éditeurs — document de travail

Issue : sans objet · Spec du domaine : docs/specs/32-modele-champs-enrichi.md, docs/specs/09-notifications.md · Points du registre : sans objet

## Cadrage

- Problème et utilisateurs : les concepteurs tapent de mémoire les noms de champs et de variables dans les éditeurs.
- Périmètre : montrer, à chaque endroit où l'on écrit une expression, un modèle ou une correspondance, les variables
  utilisables, et les insérer. Hors périmètre : les champs d'identifiant (listes déroulantes, autre chantier).
- Critères de succès (vérifiables) : un menu « Insérer… » dont chaque proposition est lisible à l'exécution.
- Contraintes : interface seulement ; aucune règle du moteur ne change.
- Validé par l'utilisateur le : demande du 2026-12-23.

## Questions ouvertes

sans objet

## Conception

- Faits vérifiés : `DossierFieldRules.validateDefinitions` (ce qu'une règle lit) ; `BusinessExpressionContext` et
  `NotificationTemplateRendering` (modèle `dossier` + `variables`) ; `ExpressionInput.vue` (menu déjà en place dans le
  concepteur de parcours) ; `TemplateVisualEditor.vue` (menu tiré des variables d'exemple de l'aperçu).
- Composants touchés : frontend (`components/expression/`, éditeurs ci-dessous).
- Scénarios de test : Vitest par éditeur ; Playwright sur les gabarits de notification.

## Lots

| Lot | Contenu | Statut (à faire, en cours, livré) | PR |
|---|---|---|---|
| 1 | Règles des champs d'un type de dossier ; gabarits de notification | livré | ci-jointe |
| 2 | Panneau « Brique » de l'éditeur BPMN (formules, correspondances, sources `dossierField:`/`variable:`, sources de notification), variables déduites du diagramme ouvert et du type de dossier. Objet et message d'une notification : envoyés tels quels, pas de menu | livré | ci-jointe |
| 3 | Modèles de documents (champs du type, mode source), paramètres libres restants du concepteur de parcours, éditeur DMN | à faire | |

Prochaine action : lot 3.

## Preuves

| Date | Commande | Résultat |
|---|---|---|
| 2026-12-23 | `npm run lint`, `typecheck`, `vitest run`, Playwright, Stryker sur les fichiers modifiés | voir la PR du lot |

## Revue de clôture

sans objet (lot 1)
