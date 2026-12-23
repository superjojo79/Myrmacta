# §188 — Assistant de mise en service : documents et notifications

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-23, l'auteur).** L'assistant (§187) gagne deux étapes facultatives, « documents » et
« notifications », et l'étape « Notifier » de l'éditeur de parcours devient complète (destinataire, gabarit, langue,
variante, objet et message).

- **Aucun droit, aucune API, aucun code serveur nouveaux.** Les écrans appellent les API des modèles existants
  (`TENANT_ADMIN`) ; le compilateur acceptait déjà ces paramètres et le moteur garde ses contrôles.
- **Brouillon jusqu'à la mise en service.** Les modèles créés restent en brouillon ; ils sont activés juste avant la
  publication du processus, qui refuse un modèle inactif.
- **Un modèle en service n'est jamais remplacé sans geste.** Les modèles sont partagés entre types. Un brouillon d'une clé
  qui a déjà une version active (nouvelle version, langue ou variante) n'est activé que s'il est coché ; l'écran donne son
  auteur et les autres types dont le processus publié, ou la liste des modèles autorisés, le désigne. Il en va de même
  d'une clé dont une version est archivée. Un brouillon plus ancien qu'une version publiée (active ou archivée) est ignoré.
  Seule une clé jamais publiée est activée d'office.
- **Relecture au clic.** Les modèles sont relus juste avant l'activation ; un écart avec l'écran arrête la mise en service.
- **Langue et variante.** Le modèle créé sur place les reporte sur l'étape. La mise en service est refusée si une étape ne
  trouverait aucune version, selon la cascade du serveur (hors valeur `variable:`, connue à l'exécution seulement).
- **Clés générées** en minuscules et tirets (forme exigée des gabarits de notification), différentes des clés connues.
- **Destinataire issu d'une saisie** (`dossierField:`, `variable:`) : possible comme dans le BPMN (§93), signalé à l'écran.
- **Champs sensibles dans les modèles de documents** : pas de blocage côté serveur (choix de l'auteur, responsabilité de
  l'utilisateur métier). L'aide à la saisie continue de ne pas les proposer.

**Limites.** L'activation et la publication ne sont pas atomiques : après un refus de publication, un modèle peut être déjà
actif. La liste des « autres types touchés » ne couvre pas un processus qu'aucun type de dossier ne démarre. Un modèle créé
se corrige dans son écran d'administration, pas dans l'assistant. Le formulaire de l'écran « Templates » ne propose
toujours ni langue ni variante.

**Protection des données.** Aucun traitement nouveau dans le code serveur. Un gabarit peut envoyer des champs du dossier
par e-mail à un destinataire saisi : finalité et destinataires restent à la charge du responsable du traitement (RGPD
art. 5 et 30).

**Impacte** : `docs/guides/GUIDE-UTILISATEUR.md` (§1), `docs/specs/44-concepteur-parcours.md`.

**Tests de référence** : `SetupAssistantTemplatesIT`, `frontend/src/views/admin/setup/setup.spec.ts`,
`frontend/e2e/pilotage-mise-en-service.spec.ts`.
