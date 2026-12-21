# Flavors et skills de conception

> **Statut : livré** (2026-12-04, décisions [§159](../decisions/159-flavors-skills-de-conception-et-ressources-mcp.md)). Prolonge
> [35](35-promotion-configuration.md) (bundle), [37](37-socle-mcp-low-code.md) et [46](46-exposition-mcp-couche-low-code.md) (MCP en conception).

Un intégrateur ou un agent configure Myrmacta concept par concept (type de dossier, BPMN, DMN, connecteurs, documents, organisation). Cette spec décrit
ce qui le guide : un **plugin de skills**, les **resources et prompts MCP**, et la **flavor**, solution métier packagée.

## 1. Flavor

Solution métier de Myrmacta, autoportante, versionnée, rejouable. D'abord pour les intégrateurs ; une flavor `maturity: mvp` est utilisable dans son
domaine (sa recette passe de bout en bout), une flavor `example` illustre sans cette garantie.

```
flavors/<id>/
  flavor.yaml        manifeste : id, version, bundle-format, maturity, requires (myrmacta, flavors), provides, prerequisites, manual-steps, recipe
  SPEC.md            spec métier (entrée)
  TRACABILITE.md     règle de la spec -> artefact
  bundle/            un fichier par artefact, répertoires du bundle de promotion
  demo/              jeu de données et recette
  i18n/<langue>/     copie du bundle aux libellés traduits
  README.md  CHANGELOG.md
```

- **Packaging :** le bundle de promotion ([35](35-promotion-configuration.md)), pas de format nouveau. Le `manifest.json` du bundle est généré au packaging.
- **Dépendances :** `requires.flavors` (id + intervalle de version) ; une clé présente dans deux flavors est un conflit. `requires.overlays` (id + intervalle, voir [51](51-overlays.md)) liste les overlays signés dont dépend la flavor : l'import la refuse en entier si l'un manque ; une flavor qui en déclare est un bundle de `bundle-format: 5`.
- **Versions :** flavor (semver), `bundle-format`, `requires.myrmacta`. Un changement de format de bundle est une version majeure de la flavor.
- **Montée de version :** nouvel import à blanc ; le plan dit CREATE, UPDATE, UNCHANGED ou CONFLICT ; BPMN, DMN et templates arrivent en brouillon ; rien n'est supprimé.
- **Valeurs d'environnement :** `{{NOM}}` ; BPMN → connecteur par `{{connector:NOM}}` (format 3, §3).
- **Étapes manuelles :** `manual-steps` obligatoire, avec chemin d'écran (membres des groupes, ACL, réglages du tenant, secrets, contrats d'opération http-rest, publication des brouillons).
- **Validation :** `FlavorBundleImportIT` importe le bundle de chaque flavor sur l'application réelle, en deux passages, puis planifie sans artefact bloqué ni en conflit.

Flavor présente : [`flavors/onboarding-collaborateur`](../../flavors/onboarding-collaborateur/README.md) (`example` : produite à l'aveugle par les skills, importable, recette à jouer sur des
simulateurs). `exemples/digital-mail-room` et les autres exemples ne migrent pas dans ce lot.

## 2. Plugin `myrmacta-design`

`plugins/myrmacta-design/` (+ `.claude-plugin/marketplace.json`) : neuf skills pour **utiliser** Myrmacta, sans convention de développement de la plateforme.
Installation : `/plugin marketplace add superjojo79/Myrmacta`, puis `/plugin install myrmacta-design@myrmacta`. Dans ce dépôt,
`scripts/vendor-ai-devkit-skills.sh` les recopie vers `.claude/skills` et `.cursor/skills`.

| Skill | Rôle |
|---|---|
| `myrmacta-flavor` | englobant : spec métier -> flavor (cadrer, produire dans l'ordre, valider, recetter, versionner) |
| `myrmacta-mcp` | modes, `dryRun`, brouillons, secrets, outils de vérification |
| `myrmacta-design-dossier-type`, `-bpmn`, `-dmn`, `-expressions`, `-connectors`, `-documents`, `-organisation` | un par concept |

Chaque skill porte une ligne « Cible » (version de Myrmacta et du MCP) et renvoie à la **resource MCP** pour la référence liée à la version du serveur. Les formes
exactes des fichiers du bundle et les modèles de BPMN vivent dans `references/`. Contrôles : `DesignPluginConsistencyTest` (outils, prompts, resources cités,
description, « Cible », aucune convention de développement, jeu de déclenchement) ; `evals/triggers.json` (demandes types et skill attendu).

## 3. Serveur MCP : resources et prompts

`spring.ai.mcp.server.capabilities` : `resource: true`, `prompt: true` (D-MCP-LC-RESOURCES). `DesignResources` et `DesignPrompts` (`infrastructure/mcp/resource`).

| Resource | Contenu |
|---|---|
| `myrmacta://guide/design` | modes, ordre de production, `dryRun`, brouillons, secrets, erreurs courantes |
| `myrmacta://reference/expressions` | langage d'expression borné |
| `myrmacta://reference/flavor-manifest` | dossier et manifeste d'une flavor |
| `myrmacta://catalog/bpmn-building-blocks` | catalogue des briques (comme `list_bpmn_building_blocks`) |
| `myrmacta://reference/bpmn-patterns` | principes (fidèle à la spec, le moins d'activités), XML des briques, notifier, échéances et minuteurs, limites de validation |
| `myrmacta://reference/bundle-files` | forme exacte de chaque fichier d'un bundle ou d'une flavor |
| `myrmacta://guide/bpmn-conception` | guide BPMN complet (borne de 192 Kio, lu à la demande) |

Les trois dernières sont **copiées au build** depuis leur source unique (`docs/guides/GUIDE-CONCEPTION-BPMN.md`, `references/` du plugin) : un agent sans accès au dépôt a donc les
mêmes références que les skills. `DesignResourcesAndPromptsTest` vérifie que les limites citées (par exemple `notificationLocale`, 20 caractères, préfixe `variable:` compris) sont celles de la palette.

Prompts : `design_flavor(specification)`, `design_dossier_type(need)`, `design_process(need)`. Garanties : aucune donnée de tenant ; resources bornées à 64 Kio ;
texte fourni borné à 20 000 caractères et délimité comme **donnée** (la balise fermante qu'il contient est neutralisée) ; même chaîne de sécurité M2M que les outils.
Tests : `McpEndpointApiTest` (liste, lecture, prompts, refus sans JWT).

## 4. Promotion en format 3

`ConfigurationBundle.FORMAT_VERSION = 3` ; `BundleParameters` (`domain.promotion.artifact`). À partir du format 3, pour BPMN, DMN, templates de documents et gabarits de notification :

- `{{NOM}}` est remplacé par le paramètre de l'import (valeur ≤ 1 024 caractères, sans caractère de contrôle), **échappée** selon le fichier (XML, HTML, texte) ; absent : artefact bloqué.
- `flowable:connectorInstanceId="{{connector:NOM}}"` devient l'identifiant de l'instance du même nom ; sans instance : bloqué (« which this import creates » si le bundle la porte : second import).
- L'export réécrit l'UUID d'un connecteur connu en `{{connector:NOM}}`.
- Un bundle de format 1 ou 2 n'est pas transformé. Une instance antérieure refuse le format 3.

Tests : `BundleParametersTest`, `ConfigurationPromotionUseCaseTest` (§159), `ConfigurationPromotionApiTest` et `MailRoomExampleIT` (export au format 3).

## 5. Limites et suites

- Comparatif sans accès au code (issue #178) : [flavors/notes-de-frais/README.md](../../flavors/notes-de-frais/README.md). Un essai par bras ; à refaire sur une autre spec avant d'en tirer une mesure.
- `FlavorBundleImportIT` accepte `-Dflavors.dir=<dossier>` pour importer à blanc une flavor produite hors dépôt.

- Les contrats d'opération http-rest ne sont pas dans le bundle ; l'importeur de flavor (contrôle des prérequis, des dépendances et des paramètres avant import) reste à faire.
- `exemples/` ne migre pas encore vers `flavors/`.
- `plan` sans secrets bloque un connecteur dont un secret est requis à la création : le plan d'une flavor s'obtient par l'application avec les secrets.
