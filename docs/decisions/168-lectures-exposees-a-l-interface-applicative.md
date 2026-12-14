# §168 — Lectures exposées à l'interface applicative

> **Statut :** ouvert · point de premier niveau · [registre](README.md)

**Décision (2026-12-13, l'auteur).** L'interface applicative (§167) peut lire un service REST par un point d'appel serveur, jamais
directement depuis le navigateur. Seule une **lecture** (opération `GET` du contrat actif de l'instance) **marquée** est appelable.

- **Marquage** : clé `uiReads` de la configuration d'une instance `http-rest`, un **texte JSON** `{operationId: [codes de groupes]}`
  (comme `customHeaders`), donc promu avec le bundle ; le contrat n'est pas dans le bundle. Un objet imbriqué serait soumis aux
  contrôles de secrets (un identifiant comme `getClientSecret` serait retiré). Bornes : 8 000 caractères, 50 opérations, 20 groupes
  par opération ; doublons de clés refusés. Absente d'un bundle importé : la cible n'expose plus rien (avertissement au plan).
- **Rôles** : les groupes d'utilisateurs de la flavor (`UserGroupsUseCase.groupsOf`), pas les rôles applicatifs.
- **Appel** : `POST /api/connectors/{instance}/reads/{operationId}` (chaîne BFF, OIDC + CSRF), corps `{pathParams, query}` seulement.
  Corps limité à 16 Kio (lu avec borne, même fragmenté ; 413 au-delà). Plafond par utilisateur (fenêtre fixe d'une minute, par JVM) : `app.connector.ui-reads.rate-limit-per-minute` (60) ; au plus `app.connector.ui-reads.max-concurrent` (16) lectures simultanées pour toute l'instance du service (429 au-delà). Les décimaux de la réponse gardent toute leur précision. Journal d'audit (`ui_read`) : utilisateur, instance,
  opération, résultat ; jamais les paramètres ni la réponse.
- **Entrée** : toute clé que le contrat ne déclare pas est refusée (le schéma n'a presque jamais `additionalProperties: false`) ;
  validation contre le contrat en `ENFORCE`, non désactivable par `contractRequestMode`.
- **Sortie** : `{status, body}`. Le corps est **réduit** aux propriétés déclarées par le schéma de la réponse du statut reçu (sinon
  `default`), à toute profondeur ; ni en-têtes, ni détail d'erreur du service. Limite assumée : un objet décrit seulement par
  `additionalProperties`/`patternProperties` ou un tableau par `prefixItems` devient `{}`/`[]` (on perd des données plutôt que d'en
  laisser passer). Plafonds : 1 000 000 caractères, 16 niveaux, 20 000 nœuds, 256 schémas dépliés par nœud.
- **Codes** : 404 non exposé (instance, opération, méthode, schéma), 403 groupe non autorisé, 400 entrée refusée, 502 service en
  échec ou réponse trop grande, 429 plafond. Messages fixes.

**Limites connues.** (1) Le retrait d'un utilisateur d'un groupe de l'IdP ne joue qu'à sa prochaine connexion (les groupes IdP sont ceux de la dernière connexion, comme pour les tâches) ; un retrait de membre local est immédiat. (2) Le marquage vise un `operationId`, pas une révision du contrat : un nouveau contrat actif qui redéfinit la même opération (autre chemin ou méthode, entrées ou réponse élargies, schéma nommé atteint modifié) est servi aux mêmes groupes. Sans le bloquer, l'administrateur en est averti : `PUT /api/connectors/{id}/contract?dryRun=true` liste `exposedReadsRedefined` (de même le `dryRun` de l'outil MCP `define_connector_contract`), y compris une opération marquée qui n'était pas encore définie, et chaque activation d'une révision qui en redéfinit une écrit `event=ui_read_redefined` (instance, opération, auteur) au journal d'audit. L'aperçu d'un import OpenAPI ne le liste pas encore. (3) Un code de groupe supprimé reste dans `uiReads` et retrouve l'accès si un groupe du même code est recréé. (4) La fenêtre du plafond par utilisateur n'est pas purgée (croissance bornée par le nombre d'utilisateurs) et vaut par JVM. (5) Une réponse jusqu'à 5 Mio est lue en mémoire avant d'être refusée au-delà de 1 000 000 caractères.

**Reste ouvert.** Distinguer 404 et 403 laisse un utilisateur authentifié découvrir quelles opérations existent pour d'autres groupes
(sans contenu) ; une faute de frappe d'`operationId` dans `uiReads` n'est vue qu'à l'appel ; le champ de saisie de `uiReads` est un
champ texte simple.
