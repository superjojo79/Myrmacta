# §158 — Contrats de requête et de réponse pour http-rest (JSON Schema, OpenAPI)

> **Statut :** clos · point de premier niveau · [registre](README.md)

Livré (2026-12-04, issue #170, mandat de l'utilisateur). Prolonge [§48](048-activation-du-connecteur-http-rest-en-role.md),
[§78](078-mapping-d-une-reponse-de-connecteur-champs.md), [§112](112-orchestration-technique-requete-construite-par-le-bpmn.md)
et [§157](157-http-rest-authentification-basic-et-en-tetes-d-instance.md).

**Constat.** `http-rest` n'avait aucun contrat : la requête était une expression JSONata (`flowable:connectorRequest`) vérifiée pour sa
seule syntaxe, la réponse `{status, body}`. Rien ne décrivait ce que le service attend ni ce qu'il renvoie.

**D-CONTRACT-OPERATIONS** — Un catalogue d'opérations par instance `http-rest` (`operationId`, méthode, chemin, paramètres, corps, réponses
par statut), en JSON Schema 2020-12 restreint, saisi à la main ou importé d'un document OpenAPI. Additif : sans contrat, rien ne change.
**D-CONTRACT-SUBSET** — Mots-clés autorisés en liste fermée ; `$ref` local `#/schemas/Nom` seulement, sans cycle ; seul `application/json`.
**D-CONTRACT-LIMITS** — 200 opérations, 200 schémas, profondeur 16, 20 000 nœuds une fois les références dépliées, `pattern` de 256
caractères sans quantificateur imbriqué, corps de 2 Mio.
**D-CONTRACT-NO-FETCH** — Le validateur tiers n'a aucun chargeur de ressources : rien n'est lu sur le réseau ni sur disque. Un `$ref`
distant refuse l'import ; `servers` et `securitySchemes` sont ignorés, l'URL et les secrets restent dans la configuration de l'instance.
**D-CONTRACT-DEPENDENCY** — Validateur : `com.networknt:json-schema-validator`. Lecteur OpenAPI : maison, limité au sous-ensemble.
**D-CONTRACT-REVISIONS** — Révisions numérotées immuables, une seule active, empreinte SHA-256 et auteur ; le contrat suit l'instance.
**D-CONTRACT-ADMIN-API** — `/api/connectors/{id}/contract` : écriture `TENANT_ADMIN` + CSRF, lecture `TENANT_ADMIN` ou `WORKFLOW_ADMIN`.
**D-CONTRACT-EXECUTION** — `flowable:connectorOperation` (littéral, avec `connectorInstanceId` littéral) : méthode, chemin et type de
contenu viennent du contrat ; `connectorRequest` ne donne que `{pathParams, query, headers, body}`. `method`, `path`, `url`,
`connectorInput` sont refusés. Au déploiement, `<instance>/<operationId>` est vérifié contre le contrat actif.
**D-CONTRACT-MODES** — `contractRequestMode` (défaut `ENFORCE` : la requête invalide ne part pas) et `contractResponseMode` (défaut `WARN` :
`connectorResult.contract` porte les écarts) ; valeurs `ENFORCE`, `WARN`, `OFF`.
**D-CONTRACT-NO-VALUE** — Un écart ne porte que le chemin et le mot-clé, jamais la valeur ; 20 écarts au plus.
**D-CONTRACT-OPENAPI-SUBSET** — L'import produit un contrat au plus aussi strict que le document : ce qui sort du sous-ensemble est
écarté avec un avertissement, jamais durci ; une opération invalide est écartée avec sa raison.
**D-CONTRACT-OPENAPI-SAFE-PARSE** — Analyseur sûr (2 Mio en octets, JSON comme YAML, avant l'analyse ; 64 niveaux, 20 alias,
clés dupliquées refusées, aucune classe instanciée) ; un `$ref` local sans nom est refusé ; le document n'est pas conservé.
**D-CONTRACT-DESIGN-AID** — Tout ce que fait l'API d'administration est aussi exposé en MCP, mode conception, avec les mêmes règles et les
mêmes cas d'usage : `list_connector_operations`, `describe_connector_operation` (gabarit des champs obligatoires de `connectorRequest`),
`get_connector_contract` (révision active ou numéro donné), `list_connector_contract_revisions`, `define_connector_contract` (`dryRun`),
`import_openapi_contract` (aperçu par défaut, `dryRun=false` pour figer). Le compte de service MCP écrit comme pour les instances
(`API_SERVICE`) ; l'API REST reste `TENANT_ADMIN`.
**D-CONTRACT-EDITOR-PICKER** — Dans l'éditeur BPMN, `connectorOperation` est une liste alimentée par le contrat actif de l'instance choisie
dans le même bloc (source `connectorOperations`, catalogue version 12) ; sans connecteur littéral, sans contrat ou en cas d'échec, saisie
libre, l'existence restant vérifiée au déploiement.

**Non livré (suites possibles).** Import par URL (garde SSRF), resynchronisation avec comparaison de révisions, schéma des webhooks
entrants, avertissement au déploiement quand un chemin `connectorResult.json.x` n'existe pas dans le schéma de réponse, mode
« opérations seulement » d'une instance.

**Impacte :** `docs/specs/06-connecteurs.md`, `docs/specs/18-connecteur-http-rest-service.md`, `docs/specs/15-serveur-mcp.md`, `frontend/src/components/workflow/bpmn-blocks`,
`docs/guides/GUIDE-CONCEPTION-BPMN.md`, `openapi/openapi.yaml`.

Tests de référence : `ContractRulesTest`, `NetworkntJsonSchemaValidatorTest`, `ExecuteContractOperationUseCaseImplTest`,
`ConnectorContractApiTest`, `ConnectorContractProcessIT`, `OpenApiContractConverterTest`, `ConnectorContractToolTest`, `McpToolCallIntegrationTest`, `valueSourceResolver.spec.ts`.
