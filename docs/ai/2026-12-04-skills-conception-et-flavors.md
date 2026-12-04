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

## Questions ouvertes

| Question | Options | Recommandation | Statut |
|---|---|---|---|
| Q1 Où vit une flavor ? | A. `flavors/` à la racine, les exemples migrent plus tard · B. `exemples/` + `flavor.yaml` partout · C. un dépôt par flavor | A | ouverte (Benoit) |
| Q2 Où vivent les skills ? | A. `.project-skills/` (même pipeline de vendor) · B. répertoire distinct diffusable comme plugin dès maintenant | A | ouverte (Benoit) |
| Q3 Resources et prompts MCP : dans cette PR ? | A. skills + flavor seulement, resources/prompts en lot suivant · B. tout dans cette PR · C. jamais | A | ouverte (Benoit) |
| Q4 Format de packaging | réutiliser le bundle de promotion | — | hypothèse |
| Q5 Numérotation du registre | §159 (le §158 est réservé à la PR #168) | — | hypothèse |

## Conception (à écrire après les décisions)

- Faits vérifiés : `McpToolModes` classe chaque outil ; `ArtifactType` + `ConfigurationBundle` (format 2) ; `scripts/vendor-ai-devkit-skills.sh`
  copie tout le répertoire d'un skill (`cp -a`), donc `references/` suit ; `check-docs.sh skills` contrôle les copies.
- Livrables de la PR (hypothèse Q1 = A, Q2 = A, Q3 = A) : les 9 skills, `flavors/README.md` et `flavors/flavor.schema.yaml` (modèle de
  manifeste commenté), spec 50, point §159, mise à jour de `.project-skills/README.md` et d'`AGENTS.md` (« Où lire »).
- Validation des skills : un test de scénario sur la flavor existante la plus proche (Digital Mail Room) — l'agent doit retrouver
  par les skills les choix de l'exemple de référence — plus `scripts/check-docs.sh`.
- Hors PR : migration de `exemples/` vers `flavors/` (touche `MailRoomExampleIT`, `scripts/demo*.sh`), importeur de flavor, MCP resources/prompts.

## Lots

| Lot | Contenu | Statut | PR |
|---|---|---|---|
| 0 | Cadrage (ce document) | en cours | — |
| 1 | Skills `myrmacta-mcp` et `myrmacta-design-*` | à faire | — |
| 2 | Skill `myrmacta-flavor`, `flavors/README.md`, modèle de manifeste, spec 50, §159 | à faire | — |

Prochaine action : décisions Q1 à Q3 de Benoit.
