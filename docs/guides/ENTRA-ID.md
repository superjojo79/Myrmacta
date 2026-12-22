# Connexion directe à Microsoft Entra ID, sans Keycloak

Ce guide installe une instance Myrmacta dont les agents se connectent avec leur compte Microsoft Entra ID, sans Keycloak
(issue [#185](https://github.com/superjojo79/Myrmacta/issues/185), [§176](../decisions/176-connexion-oidc-directe-sans-keycloak.md)).
Il remplace les §5 et §6 de [DEPLOIEMENT.md](DEPLOIEMENT.md) ; le reste du déploiement ne change pas.

> La connexion est vérifiée contre un fournisseur simulé dont les jetons ont la forme de ceux d'Entra. La recette sur un
> annuaire Entra réel reste à faire : essayer sur un annuaire ou une instance de test avant la production.

## 1. Avant de commencer

**Ce qui n'est pas disponible sans Keycloak :** l'API machine-to-machine (`/api/m2m/**`) et le serveur MCP. Les connecteurs
appelés par les workflows fonctionnent. Les connexions FAS et itsme des agents passent par Keycloak
([DEPLOIEMENT.md §19](DEPLOIEMENT.md#19-fournisseurs-didentité-belges-fas-itsme--todo-104)).

> ⚠️ **Ne supprimez jamais l'enregistrement d'application d'une instance en service.** Myrmacta identifie chaque
> utilisateur par la claim `sub`, qu'Entra calcule **par application**. Recréer l'application change l'identifiant de tous
> les utilisateurs : droits par type de dossier, tâches assignées, membres de groupes et notifications sont à refaire. Une
> application supprimée se restaure pendant **30 jours** (**Inscriptions d'applications → Applications supprimées**) ;
> [passé ce délai, c'est définitif](https://learn.microsoft.com/entra/identity-platform/howto-restore-app). Protégez-la en
> limitant ses propriétaires.

Il faut :

- un compte Entra qui peut inscrire une application et l'affecter à des utilisateurs (par exemple **Administrateur
  d'applications cloud**) ;
- l'URL publique de l'instance, en HTTPS ;
- un accès HTTPS sortant de l'instance vers `login.microsoftonline.com` et `graph.microsoft.com`.

**Une application Entra par instance.** Deux instances qui partagent le même enregistrement accepteraient les mêmes comptes
avec les mêmes rôles, et Myrmacta ne peut pas le détecter.

Les libellés ci-dessous sont ceux du [centre d'administration Microsoft Entra](https://entra.microsoft.com) ; ils peuvent
varier légèrement selon la langue et les évolutions du portail.

## 2. Inscrire l'application

1. **Inscriptions d'applications → Nouvelle inscription.**
2. Nom : par exemple `Myrmacta <tenant_id>`.
3. Types de comptes : **ce répertoire d'organisation uniquement** (locataire unique).
4. URI de redirection, plateforme **Web** : `https://<hôte>/<tenant_id>/login/oauth2/code/oidc`.
5. Après l'enregistrement, noter l'**ID d'application (client)** et l'**ID de l'annuaire (locataire)**.
6. **Authentification** : ajouter une seconde URI de redirection, `https://<hôte>/<tenant_id>/` (avec la barre oblique
   finale). C'est l'adresse de retour après la déconnexion, et Entra n'y renvoie que
   [si elle est déclarée](https://learn.microsoft.com/entra/identity-platform/v2-protocols-oidc#send-a-sign-out-request).
   Ne cocher ni les jetons d'accès ni les jetons d'identité du flux implicite.

Entra compare les URI au caractère près (schéma, chemin, barre finale). `provision-tenant.sh --entra` (§6) les affiche.

## 3. Secret client

**Certificats et secrets → Nouveau secret client.** Copier tout de suite la **Valeur** (pas l'« ID de secret ») : elle ne
sera plus affichée.

Un secret expire, au plus tard après 24 mois. Notez la date : à l'expiration, plus personne ne peut se connecter. Pour le
renouveler, créer un second secret, remplacer `OIDC_CLIENT_SECRET`, redémarrer l'instance, puis supprimer l'ancien.

## 4. Rôles d'application

**Rôles d'application → Créer un rôle d'application**, quatre fois, avec **Types de membres autorisés : Utilisateurs/Groupes**
et ces **valeurs** exactes :

| Valeur | Droits dans Myrmacta |
|---|---|
| `TENANT_ADMIN` | administration de l'instance |
| `WORKFLOW_ADMIN` | conception des workflows |
| `DOSSIER_MANAGER` | gestion des dossiers |
| `DOSSIER_VIEWER` | consultation des dossiers |

Le détail est dans le [guide utilisateur](GUIDE-UTILISATEUR.md#0-rôles-et-navigation). Ne créez pas de rôle `API_SERVICE` :
aucune connexion de navigateur ne peut le recevoir.

## 5. Affecter les utilisateurs

1. **Applications d'entreprise** → l'application → **Utilisateurs et groupes → Ajouter** : choisir les personnes et leur
   rôle. Affecter au moins un `TENANT_ADMIN`.
2. **Propriétés → Affectation requise : Oui** (recommandé). Entra refuse alors lui-même les personnes non affectées.

L'affectation d'un **groupe** demande Entra ID P1 ou P2, et les
[groupes imbriqués ne sont pas suivis](https://learn.microsoft.com/entra/identity/enterprise-apps/assign-user-or-group-access-portal).

Facultatif, dans **Configuration des jetons** :

- ajouter la revendication `email` au jeton d'ID, pour que Myrmacta connaisse l'adresse des utilisateurs (notifications) ;
- ajouter la revendication de groupes, si vous utilisez **Admin → Groupes** avec des groupes d'annuaire. Myrmacta reçoit
  alors des identifiants (GUID), à reporter dans le groupe Myrmacta.

Si votre organisation n'autorise pas les utilisateurs à consentir, accorder le consentement administrateur dans
**API autorisées**.

## 6. Configurer l'instance

Avec le script de provisionnement ([DEPLOIEMENT.md §4](DEPLOIEMENT.md#4-provisionner-un-nouveau-tenant)) :

```bash
TENANT_DB_PASSWORD='<mot-de-passe-fort>' TENANT_DB_URL=jdbc:postgresql://<host>:5432/myrmacta \
  OIDC_CLIENT_ID=<id-application> PUBLIC_BASE_URL=https://<hôte> \
  PGHOST=<host> PGPORT=5432 PGDATABASE=myrmacta PGUSER=<superuser> PGPASSWORD=<mdp-superuser> \
  scripts/provision-tenant.sh <tenant_id> --apply --instance-dir /etc/myrmacta/tenants --port 8082 \
  --entra <id-annuaire>
```

Compléter ensuite `OIDC_CLIENT_SECRET` (et les autres variables vides) dans `<tenant_id>.env`, puis démarrer l'instance.
Aucun `<tenant_id>.keycloak.sh` n'est écrit.

À la main, les variables propres à Entra sont :

```bash
OIDC_ISSUER_URI=https://login.microsoftonline.com/<id-annuaire>/v2.0
OIDC_CLIENT_ID=<id-application>
OIDC_CLIENT_SECRET=<valeur-du-secret>
APP_SECURITY_OIDC_TENANT_CLAIM=tid
APP_SECURITY_OIDC_TENANT_CLAIM_VALUE=<id-annuaire>   # en minuscules
APP_SECURITY_OIDC_ROLES_CLAIM=roles
OAUTH2_ISSUER_URI=                                   # laisser vide
M2M_TRUSTED_CLIENT_IDS=                              # laisser vide
```

Si vos rôles d'application portent d'autres valeurs, les déclarer par rôle, séparées par des virgules :
`APP_SECURITY_OIDC_ROLES_TENANT_ADMIN`, `…_WORKFLOW_ADMIN`, `…_DOSSIER_MANAGER`, `…_DOSSIER_VIEWER`.

L'instance refuse de démarrer avec un émetteur `common`, `organizations` ou `consumers`, sans valeur attendue pour `tid`,
ou si aucune valeur ne donne `TENANT_ADMIN`.

## 7. Vérifier

1. Ouvrir `https://<hôte>/<tenant_id>/` : la page de connexion Microsoft apparaît.
2. Se connecter avec le compte `TENANT_ADMIN` : l'application s'ouvre avec les menus d'administration.
3. Se connecter, en fenêtre privée, avec un compte sans rôle : Entra le refuse (affectation requise), ou Myrmacta affiche
   « Accès refusé ».
4. Se déconnecter : retour à l'instance, qui redemande une connexion.

**Droits par type de dossier.** L'identifiant `sub` n'est pas celui qu'affiche Entra : un utilisateur apparaît dans
l'annuaire de Myrmacta après sa première connexion, et c'est là qu'on le choisit pour lui donner un droit.

## 8. Déconnexion et retraits d'accès

- Se déconnecter de Myrmacta ferme aussi la session Entra du navigateur. Comme l'instance relance la connexion au retour,
  Microsoft propose alors de choisir un compte ou, sur un poste joint à l'annuaire, peut reconnecter sans saisie.
- Un rôle retiré dans Entra ne prend effet qu'à la **connexion suivante** : une session ouverte garde ses rôles.
- Si Entra est indisponible, personne ne peut se connecter : il n'y a pas de compte local de secours. Prévoyez des comptes
  d'urgence côté Entra.

## 9. Dépannage

| Symptôme | Cause probable |
|---|---|
| Erreur Microsoft `AADSTS50011` | URI de redirection différente de celle déclarée. Comparer avec le §2 ; derrière un proxy, vérifier les en-têtes `X-Forwarded-*` ([DEPLOIEMENT.md §3](DEPLOIEMENT.md#3-routage-par-chemin-décision-n-14)). |
| Erreur Microsoft `AADSTS50105` | Compte non affecté à l'application (§5). |
| Erreur Microsoft `AADSTS7000215` ou `AADSTS7000222` | Secret faux (l'ID copié à la place de la valeur) ou expiré (§3). |
| Page « Accès refusé » | Journal `SECURITY_AUDIT`, événement `oidc_access_refused` et son `reason` (ci-dessous). |
| Après la déconnexion, on reste sur une page Microsoft | La seconde URI de redirection manque (§2). |
| L'instance ne démarre pas | Le message dit quel réglage manque (§6) ; vérifier aussi l'accès à `login.microsoftonline.com`. |

| `reason` | À vérifier |
|---|---|
| `tenant_claim_missing` | `APP_SECURITY_OIDC_TENANT_CLAIM` doit valoir `tid`. |
| `tenant_mismatch` | Le compte vient d'un autre annuaire, ou `APP_SECURITY_OIDC_TENANT_CLAIM_VALUE` n'est pas l'ID de l'annuaire. |
| `no_recognised_role` | Aucun rôle d'application affecté, ou valeurs différentes de celles du §4. |

## Instance existante sous Keycloak

Il n'y a pas de migration automatique. Les identifiants changent : droits par type, assignations et groupes sont à refaire.
