# §192 — Champs inconnus d'un modèle signalés au bilan de mise en service

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-30, applique l'issue #314 : signaler, à la mise en service, les champs cités par un modèle de document et absents du type).**

- **Nouvel avertissement du bilan.** Le bilan §183 gagne `TEMPLATE_UNKNOWN_FIELD`, de gravité `WARNING` : un modèle de
  document qui cite un champ que le type ne déclare pas serait refusé à la génération (422, §191) ; l'administrateur le
  sait dès la mise en service, pas au premier dossier.
- **Jamais bloquant.** `ready()` reste vrai : l'avertissement n'empêche pas l'activation. L'assistant §187 active le
  type quand même et affiche l'avertissement, avec le lien de correction vers l'éditeur de modèles.
- **Extraction des références.** Un port de sortie du domaine (`TemplateFieldReferences`, `domain/document/port/out`)
  donne les champs cités après `dossierFields`. Il est implémenté en infrastructure sur l'analyseur existant de
  `SafeThymeleafExpressionSupport` — pas une regex : ${dossierFields.x}, *{…}, #vars.dossierFields.x, les arguments
  d'utilitaires même imbriqués, l'inline [[${…}]] et les entités HTML décodées sont vus ; seul le premier segment après
  `dossierFields` compte. Un littéral 'dossierFields.x' entre guillemets, `dossierFields` seul ou une autre variable
  (motif, dossier.fields.x) ne compte pas. Un modèle illisible ne fait jamais échouer le bilan : il ne donne aucune
  référence. Le rendu et la validation existants ne changent pas.
- **Périmètre du contrôle.** Chaque étape du processus avec `documentType` est contrôlée sur la version active que
  l'exécution choisirait (même résolution que la langue, sans second appel). Si la variante ou la langue vient d'une
  variable, la version n'est pas connue : pas de contrôle. Si le type a `allowUnknownFields`, aucun avertissement : un
  champ non déclaré y est légitime. Les modèles que le type autorise pour un formulaire « document-generation »
  (`type.documentTemplateKeys`) sont contrôlés eux aussi, toutes leurs versions actives : la tâche humaine y choisit un
  modèle (choix protégé à la complétion par `DocumentTypeAllowList`) et la brique de génération rend avec
  `dossierFields`. Ne sont pas contrôlés l'outil MCP `generate_document` ni la REST `generate`, où la plateforme ne
  fournit pas `dossierFields`.

**Limites.** Un champ déclaré mais facultatif et vide à l'exécution peut encore faire échouer le rendu (les valeurs
d'exemple de l'aperçu couvrent tous les champs, §191). Seule la variable `dossierFields` est vérifiée : les autres
variables (formulaire, processus) ne le sont pas, pour la même raison qu'en §191. Une variante ou une langue absente de
l'étape : l'exécution se replie sur la variable de processus, le bilan contrôle la version par défaut. Le contrôle des
modèles autorisés se déclenche dès qu'une tâche « document-generation » existe, même si toutes les étapes de génération
ont un modèle fixé (avertissement possible à tort), et ne voit pas un `documentType` fourni par une variable de
démarrage. Une expression que l'analyseur refuse ou trop imbriquée ne cite rien ; une expression dans un commentaire
HTML ou un texte non évalué compte ; un alias `th:with` n'est pas suivi. Les gabarits de notification ne sont pas
contrôlés.

**Impacte** : `docs/specs/04-dossiers.md`, `docs/specs/08-templates-documents.md`, `docs/guides/GUIDE-UTILISATEUR.md`.

**Tests de référence** : `AssessDossierTypeReadinessUseCaseImplTest`, `SafeThymeleafFieldReferencesTest`,
`DossierTypeReadinessApiTest`, `setup.spec.ts`, `readinessLinks.spec.ts`, E2E-SETUP-4.
