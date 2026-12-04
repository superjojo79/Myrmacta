# Modèles de BPMN éprouvés

Le catalogue complet et à jour des briques est la resource `myrmacta://catalog/bpmn-building-blocks` (ou l'outil `list_bpmn_building_blocks`). Hors
ligne, les briques ci-dessous suffisent à un parcours de provisioning. Namespaces : `xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"`,
`xmlns:flowable="http://flowable.org/bpmn"`, `xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"`, `targetNamespace` libre. Le dessin
(`bpmndi`) est facultatif.

## Briques

| Besoin | Élément |
|---|---|
| Statut de workflow | `<serviceTask flowable:delegateExpression="${updateWorkflowLinkStatusTask}" flowable:targetWorkflowStatus="CODE"/>` (code de `workflow-configs`) |
| Statut du dossier | `${updateDossierStatusTask}` + `flowable:targetDossierStatus="CLOTURE"` |
| Tâche humaine, question | `<userTask flowable:formKey="user-question:<schemaKey>">` : la réponse arrive dans une variable nommée comme le champ du schéma (`decisionManager`, lue nue dans une condition de flux) |
| Tâche humaine, corriger la fiche | `<userTask flowable:formKey="dossier-fields">` |
| Appel de connecteur | `${connectorServiceTask}` + `flowable:connectorInstanceId="{{connector:SIRH}}"` + `flowable:connectorRequest="{'method':'POST','path':'/employees','headers':{'Content-Type':'application/json'},'body':{...}}"` ; mettre `flowable:async="true"` |
| Contrôle du résultat | `${businessExpressionTask}` + `flowable:formula="connectorResult.status >= 200 and connectorResult.status < 300"` + `flowable:formulaResult="appelOk"`, puis passerelle `${appelOk == true}` |
| Écrire dans le dossier | `${fieldMappingTask}` + `flowable:fieldMapping="matricule = connectorResult.json.id"` : une ligne `champ = expression` par champ (séparées par `&#10;`), champs **déclarés**, souvent `managedByWorkflow` ; relu à jour par `dossier.fields.matricule` dans les tâches suivantes |
| Calcul | `${businessExpressionTask}` (`formula`, `formulaResult`) |

## Structure d'erreur sans événement de bordure

Après chaque appel : brique de contrôle, passerelle `exclusiveGateway` avec `default=` vers une branche « échec » qui note l'étape (`formulaResult`),
enregistre l'incident dans un champ du dossier, passe le statut à `EN_INCIDENT`, puis une `userTask user-question:` « réessayer ou abandonner ».
Réessayer reboucle vers l'étape (une passerelle « reprendre où ? » teste `$exists(dossier.fields.<champ rendu par l'application>)`). Abandonner enchaîne les
suppressions, **dans l'ordre inverse de la création**, en testant d'abord que chaque ressource a bien été créée.

## Conditions de flux (grammaire stricte)

Le texte d'une `conditionExpression` est **une comparaison simple entre variables et littéraux** : `${decision == 'APPROUVER'}`, `${montant > 1000}`,
`${appelOk == true}`. **Ni point, ni parenthèse, ni appel** : `${variables.decision == 'X'}` est refusé (« conditionExpression is not allowed »). La
variable s'écrit nue : une réponse de `user-question:` se lit par le **nom du champ du schéma** (`${decision == 'APPROUVER'}`). Pour une condition plus riche,
la calculer avec « Évaluer une expression » dans une variable, puis la comparer. Tous les autres attributs XML sont des **littéraux** (pas de `${…}`).

## Pièges relevés

- `connectorRequest` : `{'method':'DELETE','path':'/users/{id}','pathParams':{'id': dossier.fields.identifiant}}` ; le chemin peut aussi se construire (`'/accounts/' & dossier.fields.id`).
- Un champ `sensitive` (par exemple l'e-mail personnel) **n'est pas lisible** par les expressions : ne pas le prévoir dans une requête.
- Dans `connectorRequest`, les littéraux texte sont entre apostrophes ; les attributs XML se protègent (`&amp;`, `&lt;`, `&quot;`).
- Une condition de passerelle est de l'UEL avec un opérateur (`${appelOk == true}`), jamais un booléen nu.
- Les variables réservées (`dossierId`, `connectorResult`, `dossier`, `variables`, `now`) ne se réaffectent pas.
- Le groupe destinataire d'une tâche se pose à l'exécution (routage, réaffectation) ; un `candidateGroups` littéral est accepté. Pour « le manager du
  dossier », stocker son identifiant dans un champ et utiliser une file de groupe, car l'assignation par expression est refusée.
