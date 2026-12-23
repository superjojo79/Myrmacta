# §187 — Assistant de mise en service : l'ossature

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-23, l'auteur).** Un écran d'administration intégré (`/admin/setup`, `TENANT_ADMIN`) guide la mise en
service d'un type de dossier : dossier, acteurs, étapes, mise en service. Ce n'est pas une flavor : aucune brique n'écrit
de configuration, et en ajouter une donnerait à `WORKFLOW_ADMIN` des droits de `TENANT_ADMIN`.

- **Aucun droit ni API d'écriture nouveaux.** L'assistant appelle les API des écrans existants, avec leurs contrôles.
- **Aucun état propre.** Il se reprend en relisant le type, ses accès, son parcours et son processus publié.
- **Le type reste inactif** jusqu'à la publication, et n'est activé que si le bilan (§183) ne signale aucun autre blocage.
  Un type déjà actif le reste : publier remplace alors le processus des nouveaux dossiers, après confirmation.
- **La publication par l'assistant** vaut relecture : c'est l'administrateur qui relit et clique. La compilation renvoie
  l'horodatage du brouillon écrit (`draftUpdatedAt`), et seul ce brouillon est publié.
- **Clé de processus générée**, jamais saisie, et différente de toute clé connue (types, parcours, configurations,
  brouillons, déploiements) : publier sur une clé existante remplacerait le processus d'un autre type.
- **Le dossier d'essai démarre seul** (demande de l'auteur avant fusion) : ouvert depuis l'assistant
  (`/dossiers/new?type=…&trial=1`), il passe à `OUVERT` et son workflow démarre, avec les droits de la personne et les
  API ordinaires. Ces appels ne sont pas atomiques : un refus laisse le dossier créé, et l'écran y mène.
- **L'éditeur d'étapes est partagé** avec le concepteur de parcours (§88).
- **Corrigé au passage.** Publier un parcours recompilé effaçait les observateurs réglés sur le workflow : la
  compilation reprend désormais ceux de la configuration existante.

**Hors de ce lot.** Création sur place des modèles de documents, gabarits de notification (lot suivant), puis des
connecteurs, tables de décision et réglages de suivi.

**Limites.** Les statuts du parcours gardent leurs valeurs par défaut (réglables dans le concepteur de parcours).
L'activation n'est pas atomique avec la publication : après un échec, le type reste inactif et un brouillon peut rester
en attente, que l'assistant propose de remplacer.

**Protection des données.** Aucune donnée personnelle nouvelle ; l'ajout d'un membre à un groupe et l'octroi d'un droit
restent journalisés comme depuis leurs écrans (§182).

**Impacte** : `docs/guides/GUIDE-UTILISATEUR.md` (§0, §1), `docs/specs/44-concepteur-parcours.md`.

**Tests de référence** : `SetupAssistantFlowApiTest`, `frontend/src/views/admin/setup/setup.spec.ts`,
`frontend/e2e/pilotage-mise-en-service.spec.ts`.
