# Concepteur de parcours compilé en BPMN (LC5)

> **Statut : livré (TODO §88, 2026-10-01) — décisions D-PARCOURS-* dans `docs/decisions/roadmap-2026/DECISIONS.md`.** Sous-lot
> **LC5** `concepteur-parcours` de la couche low-code (D0 = C, [31](31-positionnement-produit.md),
> rang 5). **Dépend de LC1** ([39](39-palette-metier-bpmn.md)) **et LC2**
> ([40](40-langage-expression-metier.md)). À affiner en `dev-lifecycle` Phase 1.

---

## 1. Constat vérifié (`main` @ `e3985fe`)

| Élément | Constat | Preuve |
|---|---|---|
| Modélisation | BPMN seul, via `bpmn-js` ou upload | `/admin/bpmn-editor`, `/admin/workflow-types` |
| Brouillons | `BpmnDraft` persisté | table `bpmn_draft` |
| Statuts | `statusDefinitions` portés par la configuration de workflow | `workflow_type_config` |
| Validation | Parseur BPMN + scanner de surfaces UEL au déploiement | §57, §69 |

## 2. Objectif

Une vue **par étapes**, lisible par un métier : une suite d'étapes, chacune avec son responsable,
ses validations, ses conditions de passage et ses actions (document, notification, connecteur,
portail, décision DMN). La vue **génère le BPMN** ; Flowable reste le moteur ; l'éditeur BPMN
reste disponible pour les experts.

## 3. Périmètre à poser (Phase 1)

- **Modèle de parcours** : nouvel artefact du domaine (étapes, transitions, actions = briques de
  LC1, conditions = expressions LC2).
- **Compilation** : parcours → BPMN déterministe, validé par le parseur existant ; aucun XML
  que le parseur refuserait.
- **Aller-retour** (point dur) : un BPMN retouché à la main ne se relit pas toujours en parcours.
  Options : verrouiller un workflow dans un mode, ou conversion à sens unique (parcours → BPMN).
- **Expressivité** : parallélisme, boucles de correction, délais, escalades — lesquels dans la
  première tranche.
- **Visualisation** : l'instance en cours reste affichée en BPMN coloré (existant) ou aussi en
  vue parcours.

## 4. Coutures

Nouveau stockage de parcours (brouillon + versions), use case de compilation, déploiement via le
chemin existant, écran dédié. Aucune modification du moteur ni de l'allowlist.

## 5. Exposition MCP

`define_parcours` (brouillon), `compile_parcours` (retourne le BPMN sans déployer), publication
selon D-MCP-LC-PUBLISH. Avec une conversion à sens unique, l'agent n'édite que le parcours.
Voir [46](46-exposition-mcp-couche-low-code.md) §4.

## 6. Risques

- Coût élevé (taille L) et dette de double représentation.
- Attentes irréalistes : le parcours ne couvrira pas tout BPMN.

## 7. Décisions à trancher

1. **D-PARCOURS-ROUNDTRIP** — verrouillage par mode ou conversion à sens unique.
2. **D-PARCOURS-SCOPE** — constructions supportées dans la première tranche.
3. **D-PARCOURS-VIEW** — suivi des instances en vue parcours ou seulement en BPMN.

## 8. Documentation impactée

`docs/guides/GUIDE-UTILISATEUR.md` (nouvel écran), `docs/guides/GUIDE-CONCEPTION-BPMN.md` (lien parcours / BPMN),
`14-edition-bpmn.md`.

## 9. Réutilisation par l'assistant de mise en service (§187)

L'assistant (`/admin/setup`) édite le parcours dont la clé est la `workflowKey` du type, avec le même composant d'étapes
(`ParcoursStepsEditor.vue`), puis le compile et publie le brouillon. La réponse de compilation porte `draftUpdatedAt`.
La compilation garde les observateurs de la configuration de workflow existante.

L'étape « Notifier » de l'éditeur propose le destinataire (`notificationTo` : adresse, `dossierField:`, `variable:`), le
gabarit, sa langue et sa variante, ou l'objet et le message (§188). Un gabarit impose le canal `EMAIL` seul. Les listes de
modèles ajoutent à ceux en service ceux qui n'ont qu'un brouillon ; la publication exige toujours un modèle actif.

Une connexion (`connectorInstanceId`) et une table de décision (`decisionTableReferenceKey`) se créent aussi depuis les
étapes de l'assistant (§189). L'aperçu d'un parcours qui cite une table non publiée répond `problem`, sans erreur serveur.

## 10. Fin du parcours (§190)

`next`, `defaultNext` et la cible d'une branche acceptent `end`. La fin du processus clôt le lien dossier/workflow
(spec 05). `closeDossierOnEnd` ajoute avant la fin une étape `closeDossierAtEnd` (identifiant réservé) qui passe le
dossier à `CLOTURE` ; `allowedDossierStatuses` ne doit alors pas contenir `DRAFT`.

## 11. Saisie et connexions dans l'assistant (§191)

La saisie du dossier, des documents, des notifications et des étapes survit au changement d'onglet (`KeepAlive`). Des
étapes non enregistrées bloquent la mise en service et le départ de l'assistant se confirme. Une connexion entrante reçoit
`processKey` et `dossierTypeCode` du type.
