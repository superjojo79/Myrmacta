---
name: myrmacta-design-bpmn
description: Concevoir un process BPMN Myrmacta à partir des briques métier : tâches humaines et formulaires, connecteurs, documents, signature, échéances, tâche externe. À utiliser pour tout parcours d'un dossier ; indique quand préférer DMN, parcours ou script.
---

Cible : Myrmacta 0.1.x, serveur MCP `myrmacta` 0.1.x (tools, resources et prompts).

# Concevoir un process BPMN

Référence : la resource MCP `myrmacta://catalog/bpmn-building-blocks` (catalogue de la palette, identique à celui de l'éditeur) et
`references/bpmn-patterns.md` (briques usuelles avec leur XML exact, structure d'erreur, pièges). Lire ce dernier avant d'écrire un BPMN.

## Méthode

1. **Dessiner d'abord en prose** : étapes, acteur de chaque étape, décisions, exceptions (refus, correction, erreur technique,
   délai dépassé). Chaque étape de la spec métier devient une tâche ou une passerelle ; noter lesquelles.
2. **Composer avec les briques de la palette** (`list_bpmn_building_blocks`) plutôt que des attributs Flowable écrits à la main.
   Les briques usuelles : changer le statut du dossier ou du workflow, générer et rattacher un document, appeler un connecteur,
   notifier, demander une signature, évaluer une expression, enregistrer des valeurs dans le dossier, rechercher des dossiers,
   calculer une échéance, créer un dossier enfant.
3. **Tâches humaines** : `userTask` avec un formulaire (`flowable:formKey`) ou `user-question:<schemaKey>` pour un choix indépendant du
   dossier ; l'assignation à un groupe se pose à l'exécution (skill `myrmacta-design-organisation`), jamais par une expression.
   Réponse d'un tiers sans compte : tâche externe via le portail.
4. **Décisions** : 2 ou 3 branches simples → passerelle exclusive (condition UEL avec opérateur) ; plusieurs critères, ou règle qui change
   plus souvent que le process → table DMN (`serviceTask flowable:type="dmn"`, skill `myrmacta-design-dmn`) ; calcul → brique
   « Évaluer une expression » (skill `myrmacta-design-expressions`).
5. **Appels externes** : `serviceTask` avec `flowable:delegateExpression="${connectorServiceTask}"` et `flowable:connectorInstanceId` ; dans une flavor,
   écrire `{{connector:NOM}}` (nom de l'instance), jamais un UUID ni le type ni une configuration en dur (skill `myrmacta-design-connectors`).
   Directement sur une instance, utiliser l'UUID de l'instance.
6. **Toujours une sortie** pour chaque erreur plausible : choix « réessayer ou abandonner », compensation, minuteur « traité ou échu ».
7. **Alternative** : un parcours (`define_parcours`, `compile_parcours`) quand le concepteur est un non-développeur ; il compile vers un BPMN.

## Production

1. `deploy_workflow` avec `dryRun=true` : le BPMN, `processDefinitionKey` (= id du `<process>`) et la configuration de statuts.
2. Corriger les messages, lire `inactiveReferences` (template en brouillon, connecteur désactivé…), puis l'appel réel : le résultat est
   un **brouillon** qu'un humain publie.

## Pièges

- `businessRuleTask`, classes Java et `candidateGroups` en expression sont refusés au déploiement.
- La première étape d'un process déclenché par un événement entrant est **asynchrone**, pour ne pas clôturer avant la confirmation du démarrage.
- Variables réservées (`dossierId`, `tenantId`, `connectorResult`…) : ne pas les affecter.
- Un process qui attend un tiers sans minuteur reste bloqué : prévoir une échéance.
