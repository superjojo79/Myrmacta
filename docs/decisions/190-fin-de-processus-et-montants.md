# §190 — Fin d'un processus, clôture du dossier et montants dans les gabarits

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-24, l'auteur : corriger les défauts relevés à l'essai réel de l'assistant).**

- **Un processus terminé clôt son lien dossier/workflow**, pour tout BPMN et pas seulement les parcours. Un écouteur
  `PROCESS_COMPLETED` (processus racine) s'en charge ; une annulation, une fin en erreur ou par « terminate » n'est pas
  concernée. Sans effet si une étape a déjà posé un statut final. Statut appliqué : si le lien est encore sur son
  statut initial, l'unique statut d'issue `COMPLETED` déclaré ; un statut non initial posé par une étape (par exemple
  « à vérifier ») est conservé ; avec plusieurs ou aucun statut `COMPLETED`, le statut courant reste (ne jamais choisir
  entre « accepté » et « refusé »). Un processus qui finit pendant son démarrage est clos à la confirmation du lien.
- **La clôture du dossier est un réglage du parcours** (`closeDossierOnEnd`), compilé en une étape « Changer le statut du
  dossier » avant la fin. Coché pour un nouveau parcours dans les écrans ; absent d'un parcours existant ou d'un appel
  MCP, il vaut « non » : une clôture ne se défait pas. Il interdit `DRAFT` dans les statuts autorisés. Clore un dossier
  déjà clos n'est plus une erreur, et le statut « au démarrage » ne rouvre pas un dossier clos.
- **Montants.** Dans les gabarits de document et de notification, un champ `MONEY` s'écrit « 1 250,50 EUR » selon la
  langue du gabarit, sinon celle du tenant ; `.amount` et `.currency` restent lisibles. Jamais d'arrondi.
- **« Fin du parcours »** se choisit dans les listes « Suite », « alors » et « Sinon ».

**Limites.** Les liens restés ouverts avant cette version ne sont pas repris : aucun événement ne les rejouera. Un
parcours déjà publié ne clôt le dossier qu'après avoir été coché, recompilé et republié (le lien, lui, se clôt sans
republication). La clôture en fin de parcours suppose que ce parcours est le dernier travail du dossier.

**Impacte** : `docs/specs/05-workflow-engine.md`, `09-notifications.md`, `44-concepteur-parcours.md`,
`docs/guides/GUIDE-UTILISATEUR.md` (§14).

**Tests de référence** : `CompleteWorkflowLinkUseCaseImplTest`, `ParcoursCompilerTest`, `SetupAssistantFlowApiTest`,
`ThymeleafNotificationTemplateRendererTest`, `ParcoursView.spec.ts`.
