---
name: myrmacta-design-dossier-type
description: Concevoir un type de dossier Myrmacta : champs, types de champs, règles (calculé, visibilité, obligation, unicité), champs sensibles, statuts. À utiliser avant tout BPMN ou formulaire, puisque tout s'y réfère.
---

Cible : Myrmacta 0.1.x, serveur MCP `myrmacta` 0.1.x (tools, resources et prompts).

# Concevoir un type de dossier

Un type de dossier est le **contrat de données** : les expressions, formulaires, mappings de connecteur, recherches et gabarits ne
peuvent référencer que des champs qu'il déclare. Le concevoir en premier.

## Méthode

1. **Lister les données par étape métier** de la spec, puis distinguer : saisie par un humain, calculée, rendue par un système
   externe (`managedByWorkflow`), pièce jointe.
2. **Choisir le type de champ** : `STRING`, `NUMBER`, `DATE`, `BOOLEAN`, `SELECT`, `FILE`, `MONEY` (`{amount, currency}`,
   `amount` est un texte décimal), `REPEATABLE_GROUP` (liste de lignes). Un `SELECT` porte ses valeurs ; ne pas en faire un texte libre.
3. **Règles** : champ calculé, visibilité, obligation et unicité se déclarent dans le champ, pas dans le BPMN. Les écrire en
   expressions bornées (skill `myrmacta-design-expressions`).
4. **Données personnelles** : marquer `sensitive`. Un champ sensible n'est pas exposé aux expressions, aux notifications ni aux vues MCP.
5. **Champs écrits par le process** (identifiants rendus par une application tierce) : `managedByWorkflow`, refusés à la saisie.
6. **Statuts** : ce sont des statuts de **workflow** (`workflow-config`), pas de nouveaux statuts de dossier. Les lister avec le
   BPMN (skill `myrmacta-design-bpmn`).
7. **Recherche** : déclarer comme recherchables les champs que le métier filtre.
8. **Langues** : les libellés suivent la convention FR/EN de la flavor (`i18n/`).

**Règles d'un champ** : `visibleWhen` et `requiredWhen` sont des textes JSONata sur `dossier.fields.<champ>` (2000 caractères au plus), par exemple
`"requiredWhen": "dossier.fields.montant > 500"`. Incompatibles avec `managedByWorkflow` ; seuls les champs simples non sensibles sont lisibles.

**Schéma de question** (`task-question-schemas/<schemaKey>.json`) : `{"schemaKey","label","fields":[{"name","label","type","required","options"}]}` ;
la réponse d'une `userTask formKey="user-question:<schemaKey>"` arrive dans une variable du nom de chaque champ, lue nue par les passerelles.

Forme du fichier JSON, propriétés d'un champ et fichier `workflow-configs/` des statuts : `myrmacta-flavor/references/bundle-files.md`.

## Production

`list_dossier_types` (éviter un doublon), `define_dossier_type` avec `dryRun=true`, corriger, puis l'appel réel. `documentTemplateKeys`
et `pieceTypes` : absents = inchangés ; fournir la liste complète pour remplacer.

## Pièges

- Changer un champ d'un type qui a déjà des dossiers : refus de compatibilité (409). Ajouter plutôt qu'enlever.
- Un champ `MONEY` utilisé dans un calcul : `$number(dossier.fields.montant.amount)`.
- Rétention et SLA ne se règlent pas ici : réglages du tenant (skill `myrmacta-design-organisation`).
