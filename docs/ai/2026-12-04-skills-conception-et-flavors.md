# Skills de conception Myrmacta et flavors — document de travail

Issue : à créer · Spec du domaine : future `docs/specs/50-flavors-et-skills-de-conception.md` ·
Points du registre : §159 (nouveau) ; D-MCP-LC-RESOURCES ([46](../specs/46-exposition-mcp-couche-low-code.md) §6, ouvert) ·
Prérequis liés : [15](../specs/15-serveur-mcp.md), [24](../specs/24-extension-mcp-flux-metier.md), [35](../specs/35-promotion-configuration.md),
[37](../specs/37-socle-mcp-low-code.md), [46](../specs/46-exposition-mcp-couche-low-code.md) ; PR #168 (contrats http-rest, non fusionnée au 2026-12-04)

## Cadrage

### Problème et utilisateurs

Les skills du dépôt (`.project-skills/`) servent à **développer la plateforme**. Rien n'encadre l'**usage** de Myrmacta :
produire un type de dossier, un BPMN, une table DMN, un connecteur, un gabarit, ni piloter le serveur MCP sans erreur
(modes conception/opération, brouillons à publier, `dryRun`, secrets saisis par un humain). Un agent ou un consultant
repart donc de zéro à chaque projet et rejoue les mêmes erreurs (la plupart sont déjà documentées dans
`GUIDE-CONCEPTION-BPMN.md` et les specs, mais éparpillées sur plus de 1 400 lignes).

Utilisateurs : consultant ou intégrateur qui configure une instance, assistant IA de conception (LC3), et l'équipe Myrmacta qui
construit des solutions de référence (Digital Mail Room, onboarding, autorisation riverain…).

Demande de Benoit : (1) des skills pour produire chaque concept ; (2) des skills pour bien utiliser le MCP ; (3) un skill
englobant qui part d'une **spec métier** et livre un **projet Myrmacta complet**, candidat à devenir une **flavor**.

### Inventaire des concepts (vérifié dans `docs/specs/`, `exemples/`, `McpToolModes`)

| Famille | Concepts | Source | Outils MCP |
|---|---|---|---|
| Données | Type de dossier ; champs (types, calculés, visibilité, obligation, unicité, `sensitive`, `managedByWorkflow`, recherche) ; statuts (`workflow-config`) ; i18n FR/EN | 17, 32, 33, 38 | `define_dossier_type`, `get_/list_dossier_types`, `list_workflow_types` |
| Processus | BPMN, briques métier (palette), tâches utilisateur, formulaires de tâche, questions, tâche externe/portail, signature, pré-vérification IA, échéance et minuteur ; parcours (alternative low-code au BPMN) ; scripts bac à sable | 05, 14, 22, 23, 26, 30, 39, 44, 45, 48 | `deploy_workflow`, `list_bpmn_building_blocks`, `define_task_question_schema`, `define_parcours`, `compile_parcours` |
| Décision | Tables DMN, évaluation et jeux de tests | 25, 28 | `deploy_decision_table`, `redeploy_decision_table`, `test_decision`, `evaluate_decision` |
| Expressions | JSONata métier borné (champs calculés, règles, `connectorRequest`, mapping de réponse) | 40, 78, 112 | `validate_expression`, `evaluate_expression`, `evaluate_dossier_rules` |
| Connecteurs | Instances (`http-rest` + contrats #168, `smtp`, `scheduler`, `imap-inbound`, `sftp-pdf-inbound`, `ebox-*`, webhooks…), authentification, secrets | 06, 18, 20, 34, 62, 87, §150–155, §157 | `list_connector_definitions`, `define_connector_instance` |
| Documents | Templates de documents (HTML, variantes, langues), gabarits de notification, aperçu | 07, 08, 09, 43, §123 | `define_document_template`, `define_notification_template`, `preview_*` |
| Organisation | Groupes et assignation, rôles et ACL, échéances et calendrier, rétention, SLA et reporting | §114, §115, §120, 16, 19–21, 29 | (groupes, ACL et réglages : écran seulement) |
| Livraison | Brouillons à publier, promotion de configuration (bundle format 2), provenance | 35, 37 | `list_pending_drafts`, `publish_draft`, `export_/import_configuration` |
| Opération | Création et traitement de dossiers, courrier, signatures | 24, 49 | `create_dossier`, `start_workflow`, `search_dossiers`… (mode opération) |

### Skills proposés

Tous écrits pour **l'utilisateur de Myrmacta** (aucune convention de développement de la plateforme dedans). Chaque `SKILL.md`
reste court ; le détail (catalogues, exemples, pièges) va dans des fichiers `references/` chargés à la demande.

| Skill | Rôle | Concepts couverts |
|---|---|---|
| `myrmacta-flavor` | **Englobant.** De la spec métier au projet complet : cadrer, découper en concepts, produire dans l'ordre de dépendance, valider, recetter, versionner | tous ; appelle les skills ci-dessous |
| `myrmacta-mcp` | Bon usage du MCP : modes, ordre des appels, brouillon puis `publish_draft`, `dryRun`, outils de validation, secrets jamais par l'agent, erreurs courantes | transverse |
| `myrmacta-design-dossier-type` | Types, champs, règles, statuts, i18n | Données |
| `myrmacta-design-bpmn` | BPMN et briques, formulaires de tâche, assignation, portail, signature, échéances ; quand préférer un parcours ou un script | Processus |
| `myrmacta-design-dmn` | Tables de décision, hit policy, jeux de tests | Décision |
| `myrmacta-design-expressions` | JSONata borné : surfaces autorisées, validation, évaluation à blanc | Expressions |
| `myrmacta-design-connectors` | Choix et configuration d'un connecteur, contrats d'opération http-rest, déclencheurs entrants, secrets | Connecteurs |
| `myrmacta-design-documents` | Templates de documents et gabarits de notification | Documents |
| `myrmacta-design-organisation` | Groupes, rôles, ACL, échéances, calendrier, rétention | Organisation |

Neuf skills. Les contrats http-rest (#168) entrent dans `myrmacta-design-connectors` une fois la PR fusionnée (sinon une section
« à venir » signalée comme telle, jamais décrite comme livrée).

### Définition de flavor (proposition)

> Une **flavor** est une solution métier de Myrmacta, **autoportante, versionnée et rejouable** : la spec du métier, la
> configuration complète qui l'implémente, les données et scénarios de recette, et la liste de ce qu'il reste à faire à la main.

Ce qu'elle contient, dans `flavors/<id>/` :

| Élément | Rôle |
|---|---|
| `flavor.yaml` | Manifeste : `id`, nom, secteur, version sémantique, langues, version minimale de Myrmacta, concepts fournis, **prérequis** (connecteurs à secrets, groupes d'identité à créer, paramètres d'environnement, rôles), **étapes manuelles** (ce que le bundle ne transporte pas) |
| `SPEC.md` | Spec métier source : acteurs, dossiers, étapes, règles, exceptions, canaux. Tout le reste en dérive ; la traçabilité règle → artefact y est écrite |
| `bundle/` | Configuration au **format 2 de la promotion** ([35](../specs/35-promotion-configuration.md) §9) : `dossier-types/`, `bpmn/`, `dmn/`, `connectors/`, `document-templates/`, `notification-templates/`, `user-groups/`, `deadlines/`, `calendar/`, `parcours/`… Importable tel quel par l'écran Promotion ou `import_configuration` |
| `demo/` | Données d'exemple et scénario de recette reproductible (comme `scripts/demo-mailroom.sh`) |
| `i18n/` | Traductions (convention de `exemples/*/en/`) |
| `README.md` | Pour un humain : ce que fait la flavor, installation, limites |

**Format de packaging : on réutilise le bundle de promotion, on n'invente pas de format.** Il existe, il est versionné, il
est validé (plan, diff, brouillons, références orphelines), il ne transporte jamais de secret. Le livrable d'une release est
l'archive `flavor-<id>-<version>.zip` (manifeste + bundle + README). Ce que le bundle ne transporte pas (secrets, ACL, réglages du
tenant, membres des groupes : spec 35 §9) devient la liste d'étapes manuelles du manifeste.

**Cycle de vie :** spec métier → conception par les skills → bundle → import à blanc (diff) → recette sur le jeu de démo → version → archive.

**Hors de cette feature :** un importeur de flavor (lecture du manifeste, contrôle des prérequis avant import), un catalogue ou
une place de marché, la licence et la facturation des flavors commerciales (§103, AGPL + licence commerciale).

### Prompts et resources MCP : faut-il y passer une partie ?

Le serveur n'expose que des tools (`resource: false`, `prompt: false`). D-MCP-LC-RESOURCES (spec 46 §6) recommande déjà `resources`
pour le catalogue de briques, la grammaire d'expression et un guide de conception, et reste ouverte.

| Contenu | Skill (dépôt) | Resource MCP | Prompt MCP |
|---|---|---|---|
| **Méthode** : ordre de production, listes de contrôle, pièges | oui, c'est sa place | non | — |
| **Référence liée à la version déployée** : catalogue de briques, grammaire JSONata, contrat de `fieldDefinitions`, guide de conception | copie qui dérive | **oui** : la vérité vient du serveur qui valide | — |
| **Points d'entrée** : « concevoir une flavor à partir de cette spec », « ajouter un connecteur » | oui | — | **oui** : un prompt MCP est utilisable par tout client MCP, même sans le dépôt |

**Hypothèse retenue :** hybride. Les skills portent la méthode et fonctionnent seuls ; les resources servent la référence
versionnée avec le serveur ; quelques prompts exposent les entrées principales. Les skills citent les resources comme source
préférée quand elles existent, et un fichier `references/` sinon, de sorte qu'aucun skill ne soit cassé avant leur livraison.
Coût : du code Java (capacités à activer, bornes de taille, tests de chaîne HTTP et sécurité, mode conception sans donnée de
dossier) et la clôture de D-MCP-LC-RESOURCES. C'est un lot à part.

## Décisions de Benoit (2026-12-04)

| Question | Décision |
|---|---|
| Q1 Où vit une flavor ? | **`flavors/` à la racine** ; les exemples actuels migrent progressivement |
| Q2 Où vivent les skills ? | **Répertoire distinct, plugin** (`plugins/myrmacta-design/`), utilisé aussi dans ce dépôt (le script de vendor le recopie) ; sans aucune convention de développement de la plateforme |
| Q3 Resources et prompts MCP | **Dans cette PR** (Java : 4 resources, 3 prompts, tests de chaîne HTTP et sécurité ; clôt D-MCP-LC-RESOURCES) |
| Utilisateurs | **Intégrateurs d'abord**, mais une flavor fournie est un **MVP utilisable** dans son domaine |
| Composition | **Une flavor peut en inclure une autre** : dépendances déclarées dans le manifeste |
| Format de packaging | Bundle de promotion (hypothèse Q4) · numérotation §159 (hypothèse Q5) |

## Compléments de cadrage (revue du 2026-12-04)

**C1 — Paramétrage par environnement.** Vérifié dans `EnvironmentParameters` (§83, §117) : le format 2 remplace `{{nom}}` dans la
**configuration des connecteurs** (toutes les valeurs texte) et dans le **groupe d'identité d'un groupe d'utilisateurs**, rien d'autre.
Un paramètre absent bloque l'artefact. Les BPMN, DMN, templates, gabarits de notification, types de dossier et le calendrier ne sont
**pas** paramétrables. Conséquence : une valeur propre à un environnement (URL, adresse e-mail technique, groupe d'identité, identifiant
externe) ne peut vivre que dans une instance de connecteur ou un groupe ; le BPMN les référence par clé. Le manifeste liste ces paramètres
(`prerequisites.environment-parameters`) et le skill `myrmacta-flavor` impose la règle. Étendre le paramétrage aux autres artefacts =
décision C1 ci-dessous.

**C2 — Compatibilité et montée de version.**
- Trois versions, sans les confondre : celle de la **flavor** (semver), le **format du bundle** (`bundle-format`, aujourd'hui 2), la
  **version minimale de Myrmacta** (`requires.myrmacta`).
- Le manifeste déclare `bundle-format` ; l'import refuse déjà un format inconnu et un artefact introduit par un format ultérieur
  (`ConfigurationBundle`). Un changement de format de bundle est une rupture : la flavor passe en version majeure et est ré-exportée.
- **Montée de version d'une flavor** = nouvel import à blanc sur l'instance : le plan dit CREATE, UPDATE, UNCHANGED ou CONFLICT par artefact
  (spec 35). BPMN, DMN et templates arrivent en **brouillon** ; rien n'est jamais supprimé. Une personnalisation de l'intégrateur apparaît
  en CONFLICT : c'est lui qui arbitre. Un `CHANGELOG.md` par flavor liste les artefacts modifiés et les étapes manuelles nouvelles.
- Versions des dépendances entre flavors : intervalle semver ; deux flavors qui portent la même clé = conflit refusé à la composition.

**C3 — Distribution du plugin et dérive.**
- `plugins/myrmacta-design/` (`.claude-plugin/plugin.json`, `skills/<nom>/SKILL.md`, `references/`) et `.claude-plugin/marketplace.json` à la racine :
  installation par `/plugin marketplace add superjojo79/Myrmacta` puis `/plugin install myrmacta-design@myrmacta`. Cursor et Claude Code, dans ce dépôt,
  reçoivent les mêmes skills par `scripts/vendor-ai-devkit-skills.sh`.
- Version du plugin = version de Myrmacta ciblée (même numéro majeur.mineur). Chaque `SKILL.md` porte une ligne **« Cible »** (version
  de Myrmacta, serveur MCP). La **source de vérité de la référence reste le serveur** (resources) : un skill y renvoie plutôt que de la copier.
- **Contrôle automatique de dérive** (test JUnit sur le dépôt) : tout outil MCP, resource ou prompt cité dans un skill existe dans le code
  (`McpToolModes`, URI des resources) ; chaque skill a un nom, une description et une ligne « Cible » valides ; aucun skill ne cite une
  convention de développement de la plateforme. Un outil renommé sans mise à jour d'un skill casse le build.

**C4 — Validation des skills.** Trois niveaux :
1. **Cohérence** (C3) : test JUnit, automatique à chaque build.
2. **Déclenchement** : `plugins/myrmacta-design/evals/triggers.json`, des demandes types avec le skill attendu (et des demandes qui ne
   doivent déclencher aucun skill). Rejouable avec l'outil d'évaluation de skills ; le jeu est versionné et la description de chaque skill
   est ajustée tant qu'il n'est pas satisfait.
3. **Production de bout en bout** : l'onboarding sert de flavor neuve. Un agent, avec les seuls skills et la spec métier d'origine (sans lire
   `exemples/onboarding-collaborateur`), produit le bundle ; un test l'**importe à blanc** (plan sans BLOCKED ni CONFLICT) et le jeu de
   démo traverse le parcours principal. L'écart avec l'exemple existant est relevé et alimente les skills. Critère MVP appliqué.
Décision C4 ci-dessous pour le périmètre dans cette PR.

**C5 — Ce qui n'est pas automatisable.** Groupes (membres), ACL, réglages du tenant, secrets et publication des brouillons ne se font qu'à
l'écran (spec 35 §9 ; `publish_draft` refusé en production). Règles : le manifeste a une section `manual-steps` **obligatoire**, générée
par le skill `myrmacta-design-organisation` et rangée en checklist ; aucun skill ne dit qu'il « configure » ces éléments, il les **liste**
avec le chemin d'écran ; le jeu de recette signale ce qui reste à faire avant de pouvoir le jouer.

**Décisions encore ouvertes pour Benoit :** C1 (étendre le paramétrage de l'import ?) et C4 (périmètre de la validation dans cette PR).
Les autres points sont des hypothèses, confirmées à la lecture de ce document.

## Conception (à écrire après les décisions)

- Faits vérifiés : `McpToolModes` classe chaque outil ; `ArtifactType` + `ConfigurationBundle` (format 2) ; `scripts/vendor-ai-devkit-skills.sh`
  copie tout le répertoire d'un skill (`cp -a`), donc `references/` suit ; `check-docs.sh skills` contrôle les copies.
- Livrables de la PR : plugin `plugins/myrmacta-design/` (9 skills, marketplace, jeu de déclenchement), resources et prompts MCP, `flavors/README.md`
  et modèle de manifeste, spec 50, point §159, mise à jour d'`AGENTS.md` (« Où lire ») et du script de vendor.
- Validation des skills : un test de scénario sur la flavor existante la plus proche (Digital Mail Room) — l'agent doit retrouver
  par les skills les choix de l'exemple de référence — plus `scripts/check-docs.sh`.
- Hors PR : migration complète de `exemples/` vers `flavors/` (touche `MailRoomExampleIT`, `scripts/demo*.sh`), importeur de flavor (contrôle des prérequis et dépendances avant import).

## Lots

| Lot | Contenu | Statut | PR |
|---|---|---|---|
| 0 | Cadrage (ce document) | en cours | — |
| 1 | Resources et prompts MCP (Java, tests) | code écrit, tests en cours | — |
| 1b | Plugin : 9 skills, marketplace, vendor | en cours | — |
| 2 | Skill `myrmacta-flavor`, `flavors/README.md`, modèle de manifeste, spec 50, §159 | à faire | — |

Prochaine action : décisions C1 et C4 de Benoit, puis terminer les skills (`myrmacta-flavor`), le test de cohérence et le manifeste.
