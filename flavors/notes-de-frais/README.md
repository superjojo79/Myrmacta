# notes-de-frais

Flavor Myrmacta : notes de frais. Barème en table DMN (50 et 500 EUR), approbation par le manager puis la direction financière, rappel au 5e et refus automatique au
10e jour ouvrable, e-mails FR et EN par gabarits, transmission à la comptabilité par connecteur.

Contenu : `SPEC.md`, `TRACABILITE.md`, `bundle/`, `demo/`, `flavor.yaml`. Installation : fournir les paramètres de `prerequisites.environment-parameters`, importer `bundle/`
(publier la DMN entre deux passages, voir `manual-steps`), puis dérouler `manual-steps`. L'application comptabilité est fictive : chemin et corps à confirmer.

## Comparatif sans accès au code (2026-12-04)

Spec neuve (`SPEC.md`, écrite pour cette flavor), deux agents sans accès au dépôt, un seul essai chacun, import réel (`FlavorBundleImportIT`, `-Dflavors.dir=…`) :

| | Avec skills et resources de cette version | Avec les skills de la version précédente |
|---|---|---|
| Activités du BPMN | 14 (référence écrite à la main : 14) | 12 |
| Import réel | propre dès le premier essai | BPMN BLOCKED : brique « Notifier » inventée (`notificationTask`) |
| Minuteurs 5 et 10 jours **ouvrables** | `computeDeadlineTask` en OUVRABLE | jours calendaires devinés (P7D, P14D) |
| Calendrier du tenant | à saisir à la main (forme alors non décrite, ajoutée depuis) | non produit |

Limites : un essai par bras, des sous-agents de même modèle, aucune boucle de correction. Indice, pas mesure.
Constat de conception : la langue des e-mails et le montant doivent être copiés dans des variables par deux activités d'évaluation avant la DMN et la notification (`exLangue`, `exMontant`) ; exposer
`dossier.fields` à la DMN et à `notificationLocale` supprimerait ces deux activités.
