---
name: myrmacta-design-bpmn
description: Concevoir un process BPMN Myrmacta à partir des briques métier : tâches humaines et formulaires, connecteurs, documents, signature, échéances, tâche externe. À utiliser pour tout parcours d'un dossier ; indique quand préférer DMN, parcours ou script.
---

Cible : Myrmacta 0.1.x, serveur MCP `myrmacta` 0.1.x (tools, resources et prompts).

# Concevoir un process BPMN

Sans accès au dépôt : les guides sont des resources MCP (`myrmacta://reference/bpmn-patterns`, `myrmacta://guide/bpmn-conception` pour le guide complet).
Référence : la resource MCP `myrmacta://catalog/bpmn-building-blocks` (catalogue de la palette, identique à celui de l'éditeur) et
`references/bpmn-patterns.md` (briques usuelles avec leur XML exact, notifier, échéances et minuteurs, structure d'erreur, limites de validation, pièges). Lire ce dernier avant d'écrire un BPMN.

## Principe directeur

Le BPMN reste **le plus proche de la spec fournie** (mêmes étapes, même ordre, mêmes mots) avec **le moins d'activités possible** : ne pas modéliser ce que
la plateforme fait seule (rappel et escalade d'échéance, participants notifiés, journal). Règles détaillées en tête de `references/bpmn-patterns.md`.

## Méthode

1. **Dessiner d'abord en prose** : étapes, acteur de chaque étape, décisions, exceptions (refus, correction, erreur technique,
   délai dépassé). Chaque étape de la spec métier devient une tâche ou une passerelle ; noter lesquelles.
2. **Composer avec les briques de la palette** (`list_bpmn_building_blocks`) plutôt que des attributs Flowable écrits à la main.
   Les briques usuelles : changer le statut du dossier ou du workflow, générer et rattacher un document, appeler un connecteur,
   notifier, demander une signature, évaluer une expression, enregistrer des valeurs dans le dossier, rechercher des dossiers,
   calculer une échéance, créer un dossier enfant.
3. **Tâches humaines** : `userTask` avec un formulaire (`flowable:formKey`) ou `user-question:<schemaKey>` pour un choix indépendant du
   dossier ; `flowable:candidateGroups="CODE"` **littéral** pour viser un groupe (skill `myrmacta-design-organisation`), jamais une expression ; sans lui, la tâche
   prend le groupe du lien de workflow ou se réassigne à l'exécution.
   Réponse d'un tiers sans compte : tâche externe via le portail.
4. **Décisions** : 2 ou 3 branches simples → passerelle exclusive (condition UEL avec opérateur) ; plusieurs critères, ou règle qui change
   plus souvent que le process → table DMN (`serviceTask flowable:type="dmn"`, skill `myrmacta-design-dmn`) ; calcul → brique
   « Évaluer une expression » (skill `myrmacta-design-expressions`).
5. **Appels externes** : `serviceTask` avec `flowable:delegateExpression="${connectorServiceTask}"` et `flowable:connectorInstanceId` ; dans une flavor,
   écrire `{{connector:NOM}}` (nom de l'instance), jamais un UUID ni le type ni une configuration en dur (skill `myrmacta-design-connectors`).
   Directement sur une instance, utiliser l'UUID de l'instance.
   **Dernier recours, après le service externe :** un code qui doit s'exécuter dans l'instance (isolation d'un analyseur de format non fiable,
   par exemple) se fait par la brique « Appeler un overlay » (`call-overlay`, `serviceTask flowable:delegateExpression="${overlayCallTask}"`,
   attributs littéraux `overlayId`, `overlayInput` (expression bornée), `overlayResult`). Le service externe reste la voie par défaut. L'overlay
   doit déjà être **installé par un administrateur** : vérifier avec `list_overlays` (jamais l'installer ni le supposer), router sur
   `<overlayResult>Ok` (un refus métier est un résultat, un échec d'appel est un incident) et déclarer l'overlay dans `requires.overlays` de la
   flavor (skill `myrmacta-flavor`), sinon l'import est refusé.
6. **Toujours une sortie** pour chaque erreur plausible : choix « réessayer ou abandonner », compensation, minuteur « traité ou échu ».
7. **Alternative** : un parcours (`define_parcours`, `compile_parcours`) quand le concepteur est un non-développeur ; il compile vers un BPMN.

## Production

1. `deploy_workflow` avec `dryRun=true` : le BPMN, `processDefinitionKey` (= id du `<process>`) et la configuration de statuts.
2. Corriger les messages, lire `inactiveReferences` (template en brouillon, connecteur désactivé…), puis l'appel réel : le résultat est
   un **brouillon** qu'un humain publie.

## Pièges

- `businessRuleTask`, classes Java et `candidateGroups` en **expression** sont refusés au déploiement (un `candidateGroups` littéral est accepté).
- Attributs de « Notifier » bornés : `notificationLocale` fait 20 caractères au plus, préfixe `variable:` compris : `variable:langueEmploye` est refusé, `variable:langue` passe. Table des limites : fin de
  `references/bpmn-patterns.md`.
- Un BPMN qui référence une décision DMN encore en brouillon est BLOCKED : publier la DMN d'abord.
- Notifier avec gabarit, calculer une échéance et minuteurs : XML exact dans `references/bpmn-patterns.md`, ne pas l'inventer.
- La première étape d'un process déclenché par un événement entrant est **asynchrone**, pour ne pas clôturer avant la confirmation du démarrage.
- Variables réservées (`dossierId`, `tenantId`, `connectorResult`…) : ne pas les affecter.
- Un process qui attend un tiers sans minuteur reste bloqué : prévoir une échéance.
