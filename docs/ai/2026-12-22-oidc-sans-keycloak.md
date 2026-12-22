# Connexion OIDC directe, sans Keycloak — document de travail

Issue : [#185](https://github.com/superjojo79/Myrmacta/issues/185) · Spec du domaine : `docs/specs/03-authentification.md`
(et `02-multi-tenant.md`) · Points du registre : §92, §104, §114 ; nouveau point à la livraison du lot 1

## Cadrage

- **Problème et utilisateurs :** une organisation qui a déjà Microsoft Entra ID doit aujourd'hui installer Keycloak pour
  utiliser Myrmacta. Branchée en direct, l'instance authentifie l'utilisateur puis le refuse (403), parce que le jeton ne
  porte ni `tenant_id` ni `realm_access.roles`.
- **Principe :** aucun code propre à un fournisseur. Deux lectures du jeton deviennent réglables (appartenance et
  rôles), et les valeurs par défaut reproduisent le comportement actuel. Entra est un jeu de réglages documenté.
- **Périmètre :** connexion des agents au BFF, refus lisible, contrôles au démarrage, provisionnement sans Keycloak,
  guide Entra, recette sur un vrai annuaire Entra.
- **Hors périmètre :** plusieurs fournisseurs sur une instance avec page de choix ; SCIM ; lecture de Microsoft Graph ;
  migration automatique des comptes d'une instance Keycloak existante ; FAS et itsme pour les agents sans Keycloak
  (§104 reste le chemin). Le machine-to-machine est un lot à part (lot 4).
- **Critères de succès :**
  1. sans nouveau réglage, le comportement Keycloak est identique : les tests existants passent sans être modifiés ;
  2. avec un fournisseur simulé dont le jeton a la forme d'Entra, un utilisateur avec rôle entre avec ce rôle ;
  3. sont refusés, sans session ni inscription à l'annuaire : mauvais annuaire, claim d'appartenance absente, aucun rôle
     reconnu ;
  4. une configuration dangereuse empêche le démarrage ;
  5. la recette est jouée sur un vrai annuaire Entra.
- **Contraintes :** aucune migration de base, aucune nouvelle dépendance d'exécution, aucun secret dans les journaux.
- **Choix Q1 à Q3 tranchés par l'utilisateur le :** 2026-12-22

## Questions ouvertes

| Question | Options | Recommandation | Statut |
|---|---|---|---|
| Q1. Fournisseur visé d'abord | Entra seul ; Entra et Google ; tout OIDC | Entra seul, sur un mécanisme générique. Google n'émet ni rôle ni groupe : il faudrait gérer les rôles dans Myrmacta, une autre fonctionnalité | tranchée le 2026-12-22 : Entra seul |
| Q2. Ce qui remplace le contrôle `tenant_id` | annuaire attendu (`tid`) et au moins un rôle ; `tenant_id` émis par Entra ; contrôle désactivable | annuaire attendu et rôle obligatoire | tranchée le 2026-12-22 : annuaire attendu et au moins un rôle |
| Q3. Identifiant de l'utilisateur chez Entra | `oid` ; `sub` | `oid` | tranchée le 2026-12-22 : `sub`, contre la recommandation |
| Rôles : app roles ou groupes | — | le réglage accepte les deux ; le guide recommande les app roles | hypothèse |
| Machine-to-machine et MCP sans Keycloak | — | lot 4, après la recette ; coupé d'ici là en mode direct | hypothèse |

## Conception

### Faits vérifiés dans le code

- `RealmAccessAuthoritiesMapper` ne lit que `realm_access.roles`, dans l'ID token.
- `TenantMembership.belongs` exige `tenant_id` égal à `app.tenant.id`. La règle est partagée par
  `KnownUserRecordingSuccessHandler` (retour de connexion) et `TenantResolutionFilter` (chaque requête).
- `getSubject()` est la clé de l'utilisateur partout : annuaire, droits par type, assignations, groupes, notifications,
  signatures. Changer d'identifiant après coup fait perdre ces liens.
- La déconnexion n'est pas bloquante : `OidcClientInitiatedLogoutSuccessHandler` revient à `/` si le fournisseur n'a pas
  d'`end_session_endpoint` (source de Spring Security 7.0). Mais `/` relance la connexion, qui peut aboutir sans saisie.
- Un refus au retour de connexion est un 403 au corps vide : l'utilisateur voit une page blanche.
- `provision-tenant.sh` écrit toujours `OAUTH2_ISSUER_URI` égal à `OIDC_ISSUER_URI`. Le décodeur M2M
  (`JwtDecoders.fromIssuerLocation`) ne contrôle pas l'audience ; seule la claim `tenant_id` protège l'instance.

### Faits vérifiés dans la documentation des fournisseurs

- **`sub` d'Entra dépend de l'enregistrement d'application** : le recréer change tous les identifiants. `oid` est stable
  dans l'annuaire et égal à l'identifiant de l'utilisateur dans Graph
  ([claims](https://learn.microsoft.com/en-us/entra/identity-platform/id-token-claims-reference)).
- `email` et `preferred_username` sont modifiables et ne doivent jamais servir à autoriser (même source). **Un filtre par
  domaine d'e-mail, évoqué dans l'issue, est donc écarté.**
- Affecter un **groupe** à une application ou à un app role demande Entra ID P1 ou P2, et les groupes imbriqués ne sont
  pas suivis ; l'affectation d'un utilisateur n'a pas cette contrainte
  ([affectation](https://learn.microsoft.com/entra/identity/enterprise-apps/assign-user-or-group-access-portal)).
- Au-delà de 200 groupes, la claim `groups` disparaît du jeton ; les app roles évitent ce cas.
- **Correction de l'issue :** Entra accepte un joker d'URI pour une application limitée aux comptes professionnels, par le
  manifeste, mais Microsoft le déconseille. On déclare l'URI exacte
  ([URI de redirection](https://learn.microsoft.com/entra/identity-platform/reply-url)).
- Entra peut émettre une claim constante `tenant_id`, au prix d'`acceptMappedClaims` ou d'une clé de signature dédiée
  ([claims personnalisées](https://learn.microsoft.com/entra/identity-platform/jwt-claims-customization)).
- Google : ni rôle ni groupe dans la référence de l'ID token, pas d'`end_session_endpoint` dans la découverte.

### Réglages proposés (`app.security.oidc`)

Noms indicatifs, défauts inchangés pour Keycloak :

| Réglage | Défaut | Entra |
|---|---|---|
| `tenant-claim` | `tenant_id` | `tid` |
| `tenant-claim-value` | `app.tenant.id` | GUID de l'annuaire |
| `roles-claim` | `realm_access.roles` | `roles` (ou `groups`) |
| `roles.<rôle>` : valeurs acceptées pour chacun des 4 rôles humains | le nom du rôle | le nom de l'app role, ou des GUID de groupes |

La table va du rôle vers les valeurs, pas l'inverse : un GUID ne passe pas proprement comme clé dans une variable
d'environnement. Une claim dont le nom contient des points est d'abord cherchée telle quelle, puis comme chemin.

### Règles de sécurité

1. **Appartenance.** Une seule règle, dans `TenantMembership`, toujours appliquée aux deux endroits. Dès que
   `tenant-claim` n'est plus `tenant_id`, au moins un rôle reconnu est exigé : `tid` prouve l'annuaire, pas le droit
   d'entrer dans Myrmacta.
2. **Un enregistrement d'application par instance.** L'audience de l'ID token, déjà vérifiée par Spring Security, sépare
   alors deux instances du même annuaire. L'application ne peut pas détecter un enregistrement partagé : le guide le dit.
3. **Démarrage refusé** si : l'émetteur accepte plusieurs annuaires (`common`, `organizations`, `consumers`) ;
   `tenant-claim` est changée sans `tenant-claim-value` ; aucune valeur ne mène à `TENANT_ADMIN`.
4. **Source.** Appartenance et rôles se lisent dans l'ID token signé, jamais dans la réponse UserInfo.
5. `API_SERVICE` reste inaccessible à une session de navigateur, même par la table de correspondance.
6. Un refus est tracé dans `SecurityAuditLog` avec son motif, sans e-mail ni nom.

### Limites acceptées, à documenter

- Un rôle retiré chez le fournisseur n'a d'effet qu'à la connexion suivante, comme avec Keycloak aujourd'hui.
- Entra indisponible : plus de connexion, et pas de compte de secours local. Prévoir des comptes d'urgence côté Entra.
- Le secret client Entra expire : date à suivre par l'exploitant.
- L'identifiant reste `sub` (Q3) : recréer l'enregistrement d'application Entra change celui de tous les utilisateurs, donc
  droits et assignations à refaire. Le guide l'écrit en avertissement, avec la restauration d'une application supprimée
  (délai à vérifier au lot 2). `sub` n'est pas l'identifiant affiché par Entra : un droit se donne après la première
  connexion, depuis l'annuaire de Myrmacta.
- Passer une instance existante de Keycloak à Entra change les identifiants : droits et assignations à refaire (déjà vrai
  au §104 pour un changement de realm).

### Composants touchés

`SecurityConfig`, `RealmAccessAuthoritiesMapper` (généralisé), `TenantMembership`, `KnownUserRecordingSuccessHandler`,
`OidcGroupsProperties` (élargi), un contrôle de démarrage, une page de
refus ; `scripts/provision-tenant.sh` ; `docker/tenant`, `.env*.example`. Domaine et ports : inchangés.

### Scénarios de test

- **Unitaires :** claim simple, imbriquée, à points, texte seul ; rôle inconnu ignoré ; `API_SERVICE` ignoré ; bornes sur le
  nombre de valeurs ; chaque refus de démarrage.
- **Chaîne HTTP et sécurité :** fournisseur OIDC simulé (découverte, JWKS, jetons signés), avec la connexion complète :
  forme Keycloak, forme Entra, et chaque refus du critère 3, y compris une claim présente dans UserInfo seulement.
- **Playwright :** page de refus.
- **Script :** `provision-tenant.sh` sans Keycloak, sur le modèle de `ProvisionTenantRealmScriptTest`.

## Lots

| Lot | Contenu | Statut | PR |
|---|---|---|---|
| 1 | Socle : réglages, appartenance, rôles, contrôles de démarrage, page de refus, fournisseur simulé, point du registre (§176) ; revue de sécurité indépendante | livré | |
| 2 | Exploitation : `provision-tenant.sh` sans Keycloak (M2M laissé vide), guide Entra pas à pas, déconnexion, specs 02 et 03 | livré | |
| 3 | Recette sur un vrai annuaire Entra de test, corrections, clôture de #185 | à faire | |
| 4 | Machine-to-machine et MCP avec Entra : jetons d'application, audience, client, annuaire ; suivi dans #185 (fait avant le lot 3, à la demande de l'auteur) | livré | |

Lot 3 : il faut un annuaire Entra de test et le droit d'y créer une application.

Prochaine action : lot 3 (annuaire Entra de test à fournir). Au lot 3, jouer aussi le §9 du guide (version du jeton,
`idtyp`, `azp`, `scope` en `api://…/.default`) et confirmer sur le vrai annuaire : la claim `email`,
le retour après déconnexion et les libellés du [guide](../guides/ENTRA-ID.md). La page de refus est couverte par la connexion complète côté serveur, pas par Playwright (elle n'est pas dans le SPA).

## Preuves

| Date | Commande | Résultat |
|---|---|---|

## Revue de clôture

| Constat | Sévérité | Correctif ou issue |
|---|---|---|
