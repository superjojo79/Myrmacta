# Fichiers du dossier `bundle/` (format 2, bientôt 3)

Un fichier par artefact, dans le répertoire de son type. **La clé de l'artefact est le nom du fichier sans extension** (lettres, chiffres, `_`, `.`,
`-`, 128 caractères au plus, pas de `..`). Le fichier `manifest.json` du bundle est **généré** au packaging : ne pas l'écrire. Aucun secret.

| Répertoire | Extension | Clé = | Contenu |
|---|---|---|---|
| `user-groups/` | `.json` | code du groupe | `{"code","label","idpGroup"}` ; `idpGroup` peut valoir `{{PARAMETRE}}`, appliqué à la création seulement |
| `dossier-types/` | `.json` | code du type | voir ci-dessous |
| `task-question-schemas/` | `.json` | `schemaKey` | `{"schemaKey","label","fields":[champ…]}` |
| `document-templates/` | `.json` | `clé.variante.langue` (`_` si vide, ex. `decision._.fr`) | `{"templateKey","variantKey","locale","label","htmlContent"}` |
| `notification-templates/` | `.json` | `clé.variante.langue` | `{"templateKey","variantKey","locale","label","subject","textBody","htmlBody"}` |
| `connectors/` | `.json` | nom de l'instance | `{"name","connectorType","enabled","config":{…},"secretFields":["…"]}` |
| `dmn/` | `.dmn` | clé de la décision | DMN 1.3 |
| `bpmn/` | `.bpmn20.xml` | `processDefinitionKey` | BPMN, id du `<process>` = clé |
| `workflow-configs/` | `.json` | `workflowKey` | voir ci-dessous |
| `reply-workflows/` | `.json` | code du type | `{"dossierTypeCode","mode","workflowKey","childTypeCode"}` |
| `deadlines/` | `.json` | code du type | `{"dossierTypeCode","fieldName","reminderDays","escalationGroup","reminderDayCount"}` (`CALENDAR` ou ouvrable) |
| `calendar/` | `.json` | `tenant` | `{"zoneId":"Europe/Brussels","weekend":"SATURDAY_SUNDAY","entries":[{"start":"2026-12-25","end":"2026-12-25","nature":"CLOSED","label":"Noël"}],"sources":[]}` ; `weekend` : `SATURDAY_SUNDAY`, `FRIDAY_SATURDAY` ou `SUNDAY_ONLY` ; `nature` : `CLOSED` ou `OPEN` |
| `parcours/` | `.json` | clé du parcours | `{"key","label","definition":{…},"inSync"}` |

## `dossier-types/<CODE>.json`

```json
{
  "code": "ARRIVEE", "label": "Arrivée d'un collaborateur", "workflowKey": "onboardingCollaborateur",
  "active": true, "allowUnknownFields": false,
  "fieldDefinitions": [
    {"name": "prenom", "label": "Prénom", "type": "STRING", "required": true, "group": "Collaborateur", "width": "HALF"},
    {"name": "emailPersonnel", "label": "E-mail personnel", "type": "STRING", "required": true, "sensitive": true},
    {"name": "profil", "label": "Profil", "type": "SELECT", "required": true, "options": ["STANDARD", "DEVELOPPEUR", "DIRECTION"], "defaultValue": "STANDARD"},
    {"name": "matricule", "label": "Matricule SIRH", "type": "STRING", "managedByWorkflow": true, "searchable": true}
  ],
  "retentionDays": null, "retentionNever": false, "slaTargetHours": null, "documentTemplateKeys": [], "pieceTypes": []
}
```

**Obligatoires, toujours écrites explicitement** : pour un champ `name`, `label`, `type` et `required` (`true` ou `false`) ; pour un type `code`, `label`,
`workflowKey`, `active`, `allowUnknownFields`, `retentionNever` ; pour un connecteur `name`, `connectorType`, `enabled` ; pour un statut `code`, `label`,
`initial`, `outcome`. Un booléen ou un nombre absent est refusé (« Cannot map null into type boolean »), pas pris pour faux. Propriétés d'un champ : `name`, `label`, `type` (`STRING NUMBER DATE BOOLEAN SELECT FILE MONEY REPEATABLE_GROUP`), `required`, `defaultValue`, `options`
(liste de textes, pour `SELECT`), `group`, `sensitive`, `fields` + `minRows` + `maxRows` (groupe répétable), `formula`, `visibleWhen`, `requiredWhen`,
`searchable`, `helpText` (500 caractères), `width` (`HALF`…), `unique`, `managedByWorkflow`. Un libellé est un **texte** ; les traductions vont dans `i18n/`.

## `workflow-configs/<workflowKey>.json`

```json
{
  "workflowKey": "onboardingCollaborateur", "label": "Arrivée d'un collaborateur",
  "onStartDossierStatus": "EN_COURS", "allowedDossierStatuses": ["OUVERT", "EN_COURS", "CLOTURE"],
  "statusDefinitions": [
    {"code": "EN_VALIDATION", "label": "En validation", "initial": true, "outcome": "NONE"},
    {"code": "PROVISIONNE", "label": "Provisionné", "initial": false, "outcome": "COMPLETED"},
    {"code": "REFUSE", "label": "Refusé", "initial": false, "outcome": "CANCELLED"}
  ],
  "observerUserIds": []
}
```

`outcome` : `NONE`, `COMPLETED` ou `CANCELLED`. Le BPMN pose un statut avec la brique `${updateWorkflowLinkStatusTask}` (`flowable:targetWorkflowStatus`),
qui doit être un `code` déclaré. Statuts de dossier : `OUVERT`, `EN_COURS`, `CLOTURE`.

## `connectors/<nom>.json`

```json
{"name": "SIRH", "connectorType": "http-rest", "enabled": true,
 "config": {"webhookEnabled": false, "baseUrl": "{{SIRH_BASE_URL}}", "authMode": "STATIC_HEADER"},
 "secretFields": ["authHeaderValue"]}
```

`secretFields` nomme les champs secrets que l'humain saisit à l'import ; leur valeur n'est **jamais** dans le fichier. Champs `http-rest` :
`baseUrl`, `authMode` (`STATIC_HEADER` par défaut, `BASIC`, `OAUTH2_CLIENT_CREDENTIALS`), `authHeaderValue`, `basicUsername` / `basicPassword`,
`oauthTokenUrl`, `oauthClientId`, `oauthClientSecret`, `oauthAllowedHosts`, `customHeaders`, `maxResponseBytes`. Pour les autres types, relire
`list_connector_definitions` (schéma de configuration).

## Paramètres `{{nom}}` et références `{{connector:NOM}}`

Une valeur propre à un environnement s'écrit `{{NOM}}` (lettres, chiffres, `_`, `.`, `-`, 64 caractères au plus). L'import les remplace à partir des
valeurs que l'humain fournit ; un paramètre absent **bloque** l'artefact. Où : configuration des connecteurs, groupe d'identité d'un groupe, et, à partir
du format 3, BPMN, DMN, templates de documents et gabarits de notification (valeur échappée selon le type de fichier). Le BPMN désigne un connecteur par
`flowable:connectorInstanceId="{{connector:NOM}}"` : l'import le remplace par l'identifiant de l'instance du même **nom** sur la cible (créée par le même
import ou déjà là). Lister chaque paramètre dans `flavor.yaml` (`prerequisites.environment-parameters`).

## Pas dans le bundle

Contrats d'opération http-rest (à recréer par `define_connector_contract` / `import_openapi_contract`, à lister dans `manual-steps`), membres des
groupes, ACL, réglages du tenant, secrets, historique des versions de templates.
