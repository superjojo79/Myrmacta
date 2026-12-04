---
name: myrmacta-flavor
description: Skill englobant. À partir d'une spec métier, produire un projet Myrmacta complet (une flavor) : cadrer, découper en concepts, produire dans l'ordre, valider par import à blanc, recetter, versionner. À utiliser pour « construire une solution », « partir de cette spec », digital mail room, onboarding, etc.
---

Cible : Myrmacta 0.1.x, serveur MCP `myrmacta` 0.1.x (tools, resources et prompts).

# Produire une flavor à partir d'une spec métier

Une **flavor** est une solution métier de Myrmacta, autoportante, versionnée et rejouable. Elle s'adresse d'abord à un **intégrateur** qui la
modifie, mais doit être un **MVP utilisable** dans son domaine : le parcours principal tourne de bout en bout.
Référence de format : resource MCP `myrmacta://reference/flavor-manifest`. Prompt MCP d'entrée : `design_flavor`.

## Dossier d'une flavor : `flavors/<id>/`

| Élément | Contenu |
|---|---|
| `flavor.yaml` | manifeste (id, version, `bundle-format`, `requires`, `provides`, `prerequisites`, `manual-steps`, `recipe`) |
| `SPEC.md` | la spec métier et la **traçabilité** règle → artefact |
| `bundle/` | la configuration, **un fichier par artefact**, dans les répertoires du bundle de promotion (`dossier-types/`, `bpmn/`, `dmn/`, `connectors/`, `document-templates/`, `notification-templates/`, `user-groups/`, `deadlines/`, `calendar/`, `parcours/`, `workflow-configs/`, `task-question-schemas/`, `reply-workflows/`) |
| `demo/` | dossiers d'exemple et scénario de recette |
| `i18n/`, `README.md`, `CHANGELOG.md` | traductions, présentation, historique |

## Méthode

1. **Cadrer la spec** : acteurs, dossiers, étapes, règles, exceptions, canaux d'entrée et de sortie, volumes, langues. Écrire les **hypothèses**
   et poser à l'humain les questions qui changent le résultat, **une à la fois**, avec options et recommandation. Écrire `SPEC.md`.
2. **Découper par concept** et ordonner par dépendance (données → documents → connecteurs → décisions → process → organisation).
   Pour chaque règle de la spec, noter l'artefact qui l'implémente.
3. **Produire chaque artefact avec son skill** :
   `myrmacta-design-dossier-type`, `myrmacta-design-documents`, `myrmacta-design-connectors`, `myrmacta-design-dmn`,
   `myrmacta-design-expressions`, `myrmacta-design-bpmn`, `myrmacta-design-organisation`. Usage du serveur : `myrmacta-mcp`.
4. **Valeurs propres à un environnement** : une URL, une adresse technique, un identifiant d'identité ou un compte ne vivent que dans une
   **instance de connecteur** ou un **groupe**, exprimés en `{{paramètre}}` ; le BPMN les référence par clé. Lister chaque paramètre dans
   `prerequisites.environment-parameters`.
5. **Dépendances** : si la flavor s'appuie sur une autre, la déclarer dans `requires.flavors` (id + intervalle de version), ne jamais en copier
   les artefacts. Une même clé dans deux flavors est un conflit.
6. **Ce qui ne s'automatise pas** : membres des groupes, ACL, réglages du tenant, secrets et publication des brouillons. Remplir `manual-steps`
   en checklist avec le chemin d'écran ; ne jamais écrire qu'ils sont « configurés ».
7. **Valider** : `deploy_workflow`, `deploy_decision_table` et `define_*` en `dryRun`, puis `import_configuration` **à blanc** sur le bundle :
   aucun artefact BLOCKED ni CONFLICT. Corriger jusqu'au plan propre.
8. **Recetter** : écrire `demo/recipe.md` : un dossier d'exemple traverse le parcours principal, avec le résultat attendu à chaque étape et
   ce qui doit être fait à la main avant de pouvoir le jouer. Une flavor `maturity: mvp` n'est livrée que si cette recette passe.
9. **Versionner** : version sémantique ; `bundle-format` = format du bundle exporté par l'instance ; `CHANGELOG.md` liste les artefacts modifiés
   et les nouvelles étapes manuelles. Un changement de format de bundle est une version majeure.

## Montée de version

Une nouvelle version s'applique par un nouvel import à blanc : le plan dit CREATE, UPDATE, UNCHANGED ou CONFLICT. BPMN, DMN et templates arrivent
en brouillon, rien n'est supprimé. Une personnalisation de l'intégrateur apparaît en CONFLICT : il arbitre.

## À ne pas faire

- Inventer un format : le bundle de promotion est le format.
- Mettre un secret, un mot de passe ou un jeton dans la flavor, y compris dans la démo.
- Livrer sans recette, ou en cachant ce qui reste manuel.
