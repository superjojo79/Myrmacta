# §183 — Bilan de mise en service d'un type de dossier

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-23, l'auteur).** Pour chaque type de dossier, la plateforme calcule depuis l'état réel ce qui empêche de
traiter un dossier, et mène à l'écran qui corrige. C'est le premier lot de l'assistant de mise en service, qui le relira.

- **Calculé, jamais mémorisé.** Aucune table ni état propre : `GET /api/dossier-types/{code}/readiness` (`TENANT_ADMIN`)
  relit le type, le processus **publié** de sa clé et les ressources que ce processus désigne.
- **Deux gravités.** Un *blocage* (le type n'est pas en service) ou un *avertissement*. La gravité est fixée par le
  contrôle, pas par le tenant.
- **Blocages.** Type inactif ; personne n'a le droit EDIT ; workflow sans configuration ; processus absent ou seulement
  en brouillon ; ressource d'une brique absente ou non activée (gabarit de notification compris, que le déploiement ne
  vérifie pas) ; table de décision ou formulaire de tâche absent ; groupe absent, vide, ou membres sans droit EDIT ;
  connecteur dont la configuration n'est plus valide ; aucune version active d'un modèle pour la langue écrite dans l'étape.
- **Avertissements.** Tâche sans groupe ni personne (les personnes qui modifient le dossier la voient) ; brouillon plus
  récent que le processus ; groupe de l'IdP sans membre connu ; droit EDIT d'une partie du groupe seulement ; langue de
  repli ; modèle proposé aux agents non actif ; calendrier sans jour férié avec un délai en jours ouvrables ; délai cible
  sans alertes SLA.
- **Ce que le bilan ne voit pas.** Il ne simule pas l'exécution : une valeur tirée d'une variable (langue, variante,
  destinataire) n'est pas devinée, ni les workflows de réponse du courrier, ni les sous-processus d'un autre type.
  « Rien ne bloque » veut dire qu'aucun de ces écarts n'est présent, pas que le processus est juste : un dossier d'essai
  reste nécessaire.
- **Secrets.** Le bilan ne rend que des codes, des noms et des clés. Le message d'erreur d'un connecteur, qui peut reprendre
  une valeur de configuration, n'est pas renvoyé.

**Protection des données.** Aucune donnée personnelle nouvelle, et aucun identifiant d'utilisateur dans la réponse.
