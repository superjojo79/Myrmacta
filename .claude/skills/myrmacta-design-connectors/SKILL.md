---
name: myrmacta-design-connectors
description: Choisir et configurer un connecteur Myrmacta (http-rest, e-mail, SFTP, scheduler, eBox…), décrire ses opérations par un contrat, brancher ses entrées et sorties. À utiliser pour toute intégration avec un système externe ; les secrets ne passent jamais par l'agent.
---

Cible : Myrmacta 0.1.x, serveur MCP `myrmacta` 0.1.x (tools, resources et prompts).

# Concevoir un connecteur

## Méthode

1. **Choisir le type** : `list_connector_definitions` (types, rôles TRIGGER ou SERVICE, schéma de configuration). Un déclencheur entrant
   (e-mail, SFTP, scheduler, webhook) crée un dossier ; un connecteur de service est appelé par un `serviceTask`.
2. **Créer l'instance sans secrets** : `define_connector_instance` avec `dryRun=true` d'abord. Lister pour l'humain les champs secrets
   (mot de passe, jeton, clé privée) qu'il saisit dans l'écran d'admin. Ne jamais les demander ni les écrire.
3. **http-rest** :
   - `baseUrl` est obligatoire dès que l'instance porte un secret d'appel sortant : `authHeaderValue` (STATIC_HEADER), `BASIC` ou des
     en-têtes d'instance — sans elle, l'URL serait libre à chaque appel et le secret partirait vers l'hôte choisi par le processus ;
   - authentification : `STATIC_HEADER`, `BASIC` ou `OAUTH2_CLIENT_CREDENTIALS` ;
   - décrire les opérations dans un **contrat** : `define_connector_contract` (JSON Schema) ou `import_openapi_contract` (document
     OpenAPI figé à l'import) ; consulter avec `list_connector_operations` et `describe_connector_operation`.
   - le BPMN choisit une opération par son identifiant ; une requête qui viole le schéma n'est pas envoyée.
4. **Dans le BPMN** : l'UUID de l'instance ; requête construite par `flowable:connectorRequest` (JSONata, `{method, path, pathParams,
   query, headers, body}`) ; réponse lue dans `connectorResult.json` ; écriture dans des champs **déclarés** par la brique
   « Enregistrer des valeurs dans le dossier ».
5. **Erreurs** : prévoir réessayer ou abandonner, et la compensation (par exemple `DELETE`) quand plusieurs systèmes sont appelés.

## Pièges

- `STATIC_HEADER` : `authHeaderValue` est la valeur **complète de l'en-tête `Authorization`** (`Bearer …`), secret, et exige `baseUrl` (le BPMN donne alors un
  `path`, pas une `url`). Un autre nom d'en-tête (clé d'API) se pose par
  `customHeaders` (objet JSON `{"X-Api-Key":"…"}`, secret aussi, `baseUrl` obligatoire).
- Chemin avec marqueurs : `'path': '/users/{id}'` et `'pathParams': {'id': dossier.fields.identifiantIam}` (une valeur par marqueur, encodée comme un segment).
- `Content-Type` n'est jamais posé tout seul : l'ajouter dans `headers`.
- Un `Authorization` fourni par l'appelant est supprimé quand l'instance porte une authentification.
- Les URL sortantes sont filtrées (pas d'adresse interne) ; `localhost` n'est accepté qu'en environnement local.
- Chaque environnement a ses propres URL : les déclarer comme paramètres d'environnement `{{NOM}}` dans le fichier du connecteur.
- Lire un service depuis l'interface applicative : marquer l'opération (un `GET` du contrat) dans la clé `uiReads` de l'instance
  (`{"getClient": ["AGENTS"]}`, groupes d'utilisateurs). Le contrat doit donner un schéma de réponse : seuls les champs qu'il nomme sont rendus.
- Un contrat d'opération n'est **pas** dans le bundle : le noter dans `manual-steps` de la flavor (ou fournir le document OpenAPI dans `demo/`).
- OAuth2 : `authMode=OAUTH2_CLIENT_CREDENTIALS`, `oauthTokenUrl`, `oauthClientId`, `oauthClientSecret` (secret), `oauthAllowedHosts`. Forme du fichier :
  `myrmacta-flavor/references/bundle-files.md`.
