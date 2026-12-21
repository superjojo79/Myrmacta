---
name: myrmacta-flavor
description: Skill englobant. À partir d'une spec métier, produire un projet Myrmacta complet (une flavor) : cadrer, découper en concepts, produire dans l'ordre, valider par import à blanc, recetter, versionner. À utiliser pour « construire une solution », « partir de cette spec », digital mail room, onboarding, etc.
---

Cible : Myrmacta 0.1.x, serveur MCP `myrmacta` 0.1.x (tools, resources et prompts).

# Produire une flavor à partir d'une spec métier

Une **flavor** est une solution métier de Myrmacta, autoportante, versionnée et rejouable. Elle s'adresse d'abord à un **intégrateur** qui la
modifie, mais doit être un **MVP utilisable** dans son domaine : le parcours principal tourne de bout en bout.
Référence de format : resource MCP `myrmacta://reference/flavor-manifest` et `references/bundle-files.md` ou resource `myrmacta://reference/bundle-files` (forme exacte de chaque fichier du bundle,
à lire **avant** d'écrire le premier artefact). Prompt MCP d'entrée : `design_flavor`.

## Dossier d'une flavor : `flavors/<id>/`

| Élément | Contenu |
|---|---|
| `flavor.yaml` | manifeste (id, version, `bundle-format`, `requires`, `provides`, `prerequisites`, `manual-steps`, `recipe`) |
| `SPEC.md` | la spec métier (donnée d'entrée, non modifiée par la production) |
| `TRACABILITE.md` | pour chaque règle de la spec, l'artefact qui l'implémente |
| `bundle/` | la configuration, **un fichier par artefact**, dans les répertoires du bundle de promotion (`dossier-types/`, `bpmn/`, `dmn/`, `connectors/`, `document-templates/`, `notification-templates/`, `user-groups/`, `deadlines/`, `calendar/`, `parcours/`, `workflow-configs/`, `task-question-schemas/`, `reply-workflows/`) |
| `demo/` | dossiers d'exemple et scénario de recette |
| `i18n/<langue>/` | copie des fichiers de `bundle/` dont les libellés sont traduits, mêmes clés |
| `README.md`, `CHANGELOG.md` | présentation, historique |

## Méthode

1. **Cadrer la spec** : acteurs, dossiers, étapes, règles, exceptions, canaux d'entrée et de sortie, volumes, langues. Écrire les **hypothèses**
   et poser à l'humain les questions qui changent le résultat, **une à la fois**, avec options et recommandation. Écrire `SPEC.md`.
2. **Découper par concept** et ordonner par dépendance (données → documents → connecteurs → décisions → process → organisation).
   Pour chaque règle de la spec, noter l'artefact qui l'implémente.
3. **Produire chaque artefact avec son skill** (formes de fichier : `references/bundle-files.md`) :
   `myrmacta-design-dossier-type`, `myrmacta-design-documents`, `myrmacta-design-connectors`, `myrmacta-design-dmn`,
   `myrmacta-design-expressions`, `myrmacta-design-bpmn`, `myrmacta-design-organisation`. Usage du serveur : `myrmacta-mcp`.
4. **Valeurs propres à un environnement** : une URL, une adresse technique, un identifiant d'identité ou un compte s'écrivent `{{PARAMETRE}}`
   (connecteurs, groupes, BPMN, DMN, templates et gabarits : format 3). Un BPMN désigne un connecteur par `{{connector:NOM}}`, jamais par un UUID :
   l'import le remplace par l'instance de ce nom. Lister chaque paramètre dans `prerequisites.environment-parameters`.
5. **Dépendances** : si la flavor s'appuie sur une autre, la déclarer dans `requires.flavors` (id + intervalle de version), ne jamais en copier
   les artefacts. Une même clé dans deux flavors est un conflit.
   Un overlay signé appelé par un BPMN (brique `call-overlay`) se déclare dans `requires.overlays` (`id` + intervalle de version, par exemple
   `>=1.2.0 <2.0.0`, 20 au plus) : la flavor est alors un bundle de `bundle-format: 5`, et chaque `overlayId` du BPMN doit y figurer. L'import est refusé
   en entier si l'overlay manque ou n'a pas la bonne version. Le lister dans `prerequisites` : son installation est une étape d'administrateur
   (`list_overlays` montre ce qui est installé), pas un artefact du bundle. Par MCP : `requiredOverlays` de `import_configuration`.
6. **Ce qui ne s'automatise pas** : membres des groupes, ACL, réglages du tenant, secrets et publication des brouillons. Remplir `manual-steps`
   en checklist avec le chemin d'écran ; ne jamais écrire qu'ils sont « configurés ».
7. **Valider** (sans instance : relire chaque fichier contre `references/bundle-files.md` et vérifier que les XML sont bien formés ; avec une instance :)  `deploy_workflow`, `deploy_decision_table` et `define_*` en `dryRun`, puis `import_configuration` **à blanc** sur le bundle :
   aucun artefact BLOCKED ni CONFLICT. Un BPMN qui référence un connecteur ou un template que l'import crée est BLOCKED au premier passage : relancer l'import
   une seconde fois. Un BPMN qui référence une **DMN** est BLOCKED tant que la DMN est un brouillon : la publier entre les deux passes.
   Corriger jusqu'au plan propre ; un artefact BLOCKED qui n'est pas l'un de ces cas est une erreur, pas une étape manuelle. Limites à connaître avant
   d'écrire : table en fin de `myrmacta-design-bpmn/references/bpmn-patterns.md` (par exemple `notificationLocale` : 20 caractères).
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
