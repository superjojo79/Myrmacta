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
  Corps limité à 16 Kio (lu avec borne, même fragmenté ; 413 au-delà). Plafond par utilisateur et par instance du service : `app.connector.ui-reads.rate-limit-per-minute` (60). Les décimaux de la réponse gardent toute leur précision. Journal d'audit (`ui_read`) : utilisateur, instance,
  opération, résultat ; jamais les paramètres ni la réponse.
- **Entrée** : toute clé que le contrat ne déclare pas est refusée (le schéma n'a presque jamais `additionalProperties: false`) ;
  validation contre le contrat en `ENFORCE`, non désactivable par `contractRequestMode`.
- **Sortie** : `{status, body}`. Le corps est **réduit** aux propriétés déclarées par le schéma de la réponse du statut reçu (sinon
  `default`), à toute profondeur ; ni en-têtes, ni détail d'erreur du service. Limite assumée : un objet décrit seulement par
  `additionalProperties`/`patternProperties` ou un tableau par `prefixItems` devient `{}`/`[]` (on perd des données plutôt que d'en
  laisser passer). Plafonds : 1 000 000 caractères, 16 niveaux, 20 000 nœuds, 256 schémas dépliés par nœud.
- **Codes** : 404 non exposé (instance, opération, méthode, schéma), 403 groupe non autorisé, 400 entrée refusée, 502 service en
  échec ou réponse trop grande, 429 plafond. Messages fixes.

**Reste ouvert.** Distinguer 404 et 403 laisse un utilisateur authentifié découvrir quelles opérations existent pour d'autres groupes
(sans contenu) ; une faute de frappe d'`operationId` dans `uiReads` n'est vue qu'à l'appel ; le champ de saisie de `uiReads` est un
champ texte simple.
