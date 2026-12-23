# §189 — Assistant de mise en service : connexions, tables de décision et suivi

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-23, l'auteur).** L'assistant (§187, §188) gagne les étapes facultatives « connexions » et « suivi »,
et la création de connexions et de tables de décision depuis les étapes du parcours.

- **Aucun droit ni API nouveaux.** Les écrans appellent les API existantes, toutes réservées aux administrateurs.
- **Secrets.** Ils restent dans la mémoire de l'écran le temps de la saisie, sont vidés après la création et à chaque
  changement de type de connecteur, et ne sont jamais relus : le serveur ne renvoie qu'un masque. La correction
  orthographique du navigateur est coupée sur les zones de secret.
- **Table de décision publiée à sa création**, et non à la mise en service : un processus qui cite une table non publiée
  est refusé. La clé est générée et libre (ni publiée ni en brouillon), relue juste avant la publication ; le fichier ne
  peut contenir que cette décision. Une table sans règle, ou dont une entrée ne nomme aucune variable, est refusée.
- **Suivi.** Seuls les réglages modifiés sont envoyés. Une conservation limitée est confirmée (effacement, RGPD art. 5
  § 1 e). L'étape ne se quitte pas avec une échéance saisie mais non enregistrée.
- **Correctif.** L'aperçu et la compilation d'un parcours qui cite une table absente répondaient par une erreur
  serveur : l'aperçu la signale désormais, la compilation répond 404.

**Limites.** Un parcours ne porte ni la requête ou l'opération de contrat d'un connecteur, ni les minuteurs posés sur
une tâche : la flavor « notes de frais » ne se reconstruit donc **pas** entièrement avec l'assistant seul, contrairement
au critère du cadrage pour ces deux points. Ils se règlent dans l'éditeur BPMN, et la mise en service demande
confirmation avant d'écraser ces retouches. Connexions et tables créées restent si l'on abandonne l'assistant.

**Impacte** : `docs/guides/GUIDE-UTILISATEUR.md` (§1), `docs/specs/44-concepteur-parcours.md`.

**Tests de référence** : `frontend/src/views/admin/setup/setup.spec.ts`, `frontend/e2e/pilotage-mise-en-service.spec.ts`,
`SetupAssistantFlowApiTest`.
