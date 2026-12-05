# Modèles de BPMN éprouvés

Le catalogue complet et à jour des briques est la resource `myrmacta://catalog/bpmn-building-blocks` (ou l'outil `list_bpmn_building_blocks`). Hors
ligne, les briques ci-dessous suffisent à un parcours de provisioning. Namespaces : `xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"`,
`xmlns:flowable="http://flowable.org/bpmn"`, `xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"`, `targetNamespace` libre. Le dessin
(`bpmndi`) est facultatif.

## Principes : fidèle à la spec, le moins d'étapes possible

1. **Une étape de la spec = au plus une activité.** Reprendre le vocabulaire de la spec pour les noms (`name`), dans l'ordre de la spec. Pas d'étape que la spec
   n'a pas demandée.
2. **Ne pas modéliser ce que la plateforme fait déjà** : rappel et escalade d'échéance (réglage `deadlines/`), notification des participants (mécanisme
   automatique), statut du dossier, journal, pièces jointes, droits. Une tâche humaine qui n'exige qu'une décision = une `userTask` avec `user-question:`,
   pas trois étapes.
3. **Une règle qui combine des critères = une table DMN**, pas une cascade de passerelles ; 2 branches simples = une passerelle ; un calcul = une brique
   « Évaluer une expression », pas une tâche.
4. **Fusionner** : plusieurs écritures dans le dossier = un seul `fieldMappingTask` ; un statut de workflow par jalon visible du métier seulement ; pas de
   statut intermédiaire technique.
5. **Une branche d'erreur par risque réel**, pas par appel : un chemin « échec » partagé quand plusieurs appels sont suivis de la même issue.
6. **Un minuteur par attente d'un tiers ou d'un humain** que la spec borne ; pas de minuteur sinon.
7. Avant de livrer : recompter. Si deux activités se suivent sans décision ni attente entre elles, se demander si l'une disparaît. Comparer le nombre
   d'activités à la spec (étapes, règles, exceptions) et justifier chaque écart.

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
| Notifier avec gabarit | voir « Notifier » ci-dessous |
| Calculer une échéance | `${computeDeadlineTask}` + `flowable:delaiJours`, voir « Échéance et minuteurs » |

## Notifier (e-mail avec gabarit)

```xml
<serviceTask id="mailRelance" name="E-mail : relance" flowable:async="true"
             flowable:delegateExpression="${notificationDispatchTask}"
             flowable:notificationChannels="EMAIL"
             flowable:notificationTo="dossierField:emailManager"
             flowable:notificationTemplate="relance-manager"
             flowable:notificationLocale="variable:langue"/>
```

- Un gabarit (`notification-templates/`) **exclut** `notificationSubject` et `notificationBody`, exige `notificationChannels="EMAIL"` (seul) et `notificationTo`
  écrit dans le BPMN : adresse littérale, `dossierField:<champ>` ou `variable:<nom>` (une seule adresse).
- `notificationLocale` et `notificationVariant` : clé littérale (`fr`, `en`) ou `variable:<nom>`. La valeur **entière** compte : 20 caractères au plus pour
  la langue, donc `variable:` (9) laisse **11 caractères** au nom de la variable. `variable:langueEmploye` (22) est refusé, `variable:langue` (15) passe.
  Variante : 100 caractères.
- La langue vient d'un champ du dossier : l'écrire d'abord dans une variable (brique « Évaluer une expression », `formula = dossier.fields.langue`,
  `formulaResult = langue`) puis `variable:langue`. Une variable absente ou vide = pas de langue : le gabarit sans langue répond (prévoir ce repli).
- Le gabarit n'a pas besoin d'exister au déploiement, mais il doit être **actif** à l'exécution : un gabarit importé est un brouillon, à activer.
- Sans gabarit : `notificationSubject` et `notificationBody` littéraux (une langue, pas de rendu du dossier).

## Échéance et minuteurs

```xml
<serviceTask id="calculerEcheance" flowable:delegateExpression="${computeDeadlineTask}"
             flowable:delaiJours="5" flowable:delaiOuvrable="OUVRABLE"
             flowable:rappelJours="2" flowable:rappelOuvrable="OUVRABLE"/>
<userTask id="validerManager" name="Valider" flowable:candidateGroups="MANAGER"/>
<boundaryEvent id="rappelManager" attachedToRef="validerManager" cancelActivity="false">
  <timerEventDefinition><timeDate>${echeanceRappel}</timeDate></timerEventDefinition>
</boundaryEvent>
<boundaryEvent id="echuManager" attachedToRef="validerManager" cancelActivity="true">
  <timerEventDefinition><timeDate>${echeanceDepassee}</timeDate></timerEventDefinition>
</boundaryEvent>
```

- La brique prend des **littéraux** : `delaiJours` (aujourd'hui + N), `champEcheance` (champ date non sensible, prioritaire s'il est rempli), `rappelJours`,
  `delaiOuvrable` / `rappelOuvrable` (`CALENDAIRE` par défaut, ou `OUVRABLE` : calendrier du tenant, artefact `calendar/`). Sans date ni délai, elle échoue.
- Elle pose `echeance`, `echeanceRappel` et `echeanceDepassee` (**réservées**). Un minuteur ne porte que `<timeDate>${echeanceDepassee}</timeDate>` ou
  `${echeanceRappel}` : ni `timeDuration`, ni `timeCycle`, ni autre variable.
- `cancelActivity="true"` : le minuteur retire la tâche et suit sa branche (escalade, rejet automatique). `false` : relance à côté de la tâche.
- Un minuteur par tâche, et recalculer l'échéance (la brique) **avant chaque tâche** à minuter : les deux variables sont réécrites à chaque appel.
- Chaque minuteur interrompant a une branche de sortie qui nettoie (statut, notification) puis rejoint ou termine le process.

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
- **Assignation** : `flowable:candidateGroups="CODE"` **littéral** (code d'un groupe de `user-groups/`) est la règle des flavors ; une expression
  (`${…}`) est refusée, tout comme `assignee` en expression. Sans rien, la tâche prend le groupe du lien de workflow (routage) ou reste à réassigner.
  Pour « le manager du dossier », stocker son identifiant dans un champ et utiliser une file de groupe, ou une tâche externe nominative (portail).
- **DMN en brouillon** : un BPMN qui référence une table (`decisionTableReferenceKey`) dont la décision n'est qu'un brouillon est BLOCKED à l'import,
  même si le bundle la contient. Publier les DMN (écran « Brouillons à publier »), puis relancer l'import.

## Limites de validation (ce que `deploy_workflow dryRun` refuse)

| Où | Limite |
|---|---|
| `notificationLocale` | 20 caractères, `variable:` compris ; `notificationVariant` 100 ; `notificationTo` 254 ; `notificationSubject` 200 ; `notificationBody` 4000 ; `notificationAttachmentName` 100 |
| Gabarit | exclut objet et corps littéraux ; canal `EMAIL` seul ; `notificationTo` écrit dans le BPMN |
| Condition de flux | UEL : une comparaison de variables nues et de littéraux (`${montant > 500}`) ; ni point, ni parenthèse, ni appel |
| Formule métier | JSONata borné, 2000 caractères ; `dossier.fields.x` ; pas de `${…}` |
| Attributs `flowable:*` | littéraux, sauf `connectorRequest`/`formula` (JSONata) et les sources `variable:`/`dossierField:` |
| Minuteur | `${echeanceRappel}` ou `${echeanceDepassee}` seulement |
| `candidateGroups`, `assignee` | littéral, jamais une expression |
| `businessRuleTask`, classe Java | refusés ; DMN par `serviceTask flowable:type="dmn"` |

La liste exhaustive et à jour est celle de `deploy_workflow` avec `dryRun=true` : le lancer **après chaque BPMN** et corriger tant que le message
nomme une activité. Hors instance, relire ce tableau contre le fichier avant de le livrer.
