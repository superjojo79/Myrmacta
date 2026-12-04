# §159 — Flavors, plugin de skills de conception et resources MCP

> **Statut :** clos · point de premier niveau · [registre](README.md)

Livré (2026-12-04, mandat de l'utilisateur, spec [50](../specs/50-flavors-et-skills-de-conception.md)). Clôt D-MCP-LC-RESOURCES
([spec 46](../specs/46-exposition-mcp-couche-low-code.md) §6) et prolonge [§83](roadmap-2026/DECISIONS.md) et [§117](117-promotion-de-configuration-tranche-2.md).

**D-FLAVOR-DEFINITION** — une *flavor* est une solution métier de Myrmacta, autoportante, versionnée et rejouable : spec métier, configuration
complète, jeu de recette, étapes manuelles. Elle s'adresse d'abord aux intégrateurs, mais une flavor `mvp` est utilisable dans son domaine.
Elle vit dans `flavors/<id>/` (le dossier `exemples/` ne migre pas dans ce lot). Écarté : un dépôt par flavor (lourd tant qu'il y en a peu).

**D-FLAVOR-PACKAGING** — le format est le **bundle de promotion** ([35](../specs/35-promotion-configuration.md)), pas un format nouveau, plus un manifeste
`flavor.yaml`. Une flavor peut en inclure une autre : dépendances déclarées (`requires.flavors`, identifiant et intervalle de version), jamais copiées ; une
même clé dans deux flavors est un conflit. Trois versions distinctes : celle de la flavor, le format du bundle, la version minimale de Myrmacta.

**D-SKILLS-PLUGIN** — les skills d'**usage** de Myrmacta (neuf, dont l'englobant `myrmacta-flavor` et `myrmacta-mcp`) sont un **plugin** distinct,
`plugins/myrmacta-design/` (+ `.claude-plugin/marketplace.json`), sans convention de développement de la plateforme. Dans ce dépôt, le script de vendor les
recopie comme les autres. `DesignPluginConsistencyTest` casse le build si un skill cite un outil, un prompt ou une resource inexistant.

**D-MCP-LC-RESOURCES = A, étendu aux prompts** (tranché par l'utilisateur) — le serveur déclare `resource: true` et `prompt: true` : quatre resources
(`myrmacta://guide/design`, `reference/expressions`, `reference/flavor-manifest`, `catalog/bpmn-building-blocks`), bornées à 64 Kio, sans donnée de tenant, et trois
prompts (`design_flavor`, `design_dossier_type`, `design_process`) dont le texte fourni est borné à 20 000 caractères et présenté comme une donnée.

**D-PROMO-PARAMS2** (tranché par l'utilisateur) — bundle de **format 3** : l'export écrit 3, l'import lit 1, 2 et 3. À partir du format 3, `{{NOM}}` est remplacé
dans les BPMN, tables DMN, templates de documents et gabarits de notification, avec une valeur **échappée** selon le fichier (XML, HTML, texte brut) ; une valeur
de plus de 1 024 caractères ou portant un caractère de contrôle est refusée. Dans un BPMN, `flowable:connectorInstanceId="{{connector:NOM}}"` devient l'identifiant
de l'instance de ce nom sur la cible ; l'export fait l'inverse. Un BPMN qui référence un connecteur que le même import crée est BLOQUÉ au premier passage (comme pour
un template) : un second import l'applique. Un bundle de format 2 n'est jamais transformé. Une instance qui ne lit que le format 2 refuse un bundle de format 3.
Écarté : étendre aux types de dossier et au calendrier (rien de propre à un environnement n'y figure).

**D-FLAVOR-VALIDATION** — trois niveaux : cohérence automatique des skills (test de build), jeu de déclenchement (`plugins/myrmacta-design/evals/triggers.json`), et
production d'une flavor neuve **à l'aveugle** (un agent muni des seuls skills et de la spec) puis import sur la vraie application (`FlavorBundleImportIT`). Deux passes sur
l'onboarding ont montré que les skills manquaient de la forme exacte des fichiers du bundle, du XML des briques et de la grammaire des conditions de flux : ajoutés
dans `references/`. Le test d'import a encore trouvé trois défauts de la flavor (`required` absent d'un champ, condition de flux `variables.x`, secret requis à la
création), corrigés.

**Ce que l'import ne fait toujours pas** — groupes (membres), ACL, réglages du tenant, secrets, contrats d'opération http-rest : `manual-steps` du manifeste, avec le chemin d'écran.
Les contrats d'opération ne sont pas un artefact du bundle : point ouvert (à porter par un artefact `CONNECTOR_CONTRACT` si une flavor en a besoin).

**Impacte :** `docs/specs/50-flavors-et-skills-de-conception.md`, `docs/specs/35-promotion-configuration.md`, `docs/specs/15-serveur-mcp.md`,
`docs/specs/46-exposition-mcp-couche-low-code.md`, `AGENTS.md`.
