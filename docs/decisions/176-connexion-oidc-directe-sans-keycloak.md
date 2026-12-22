# §176 — Connexion OIDC directe, sans Keycloak

> **Statut :** ouvert · point de premier niveau · [registre](README.md)

**Contexte.** Issue [#185](https://github.com/superjojo79/Myrmacta/issues/185) : une organisation qui a déjà Microsoft
Entra ID devait installer Keycloak, faute de `tenant_id` et de `realm_access.roles` dans le jeton d'Entra.

**Décisions (2026-12-22, l'auteur).** Entra ID d'abord, sur un mécanisme sans code propre à un fournisseur ; entrée
réservée au bon annuaire et à au moins un rôle reconnu ; identifiant des utilisateurs : `sub`, le standard OIDC.

**Lot 1 livré.**

- `app.security.oidc` : `tenant-claim`, `tenant-claim-value`, `roles-claim`, `roles.*`. Les défauts sont la forme Keycloak.
- Appartenance et rôles se lisent dans l'ID token signé, **jamais dans la réponse UserInfo**. Pour l'appartenance, c'est
  un changement : un `tenant_id` émis seulement par UserInfo n'est plus accepté (les realms provisionnés l'émettent dans
  les deux).
- Dès que `tenant-claim` n'est plus `tenant_id`, au moins un rôle reconnu est exigé. `API_SERVICE` n'a pas d'entrée dans
  la table.
- Démarrage refusé : émetteur ouvert à plusieurs annuaires (`common`, `organizations`, `consumers`), claim changée sans
  valeur attendue, personne ne peut être `TENANT_ADMIN`.
- Refus au retour de connexion : 403 avec une page (sans donnée ni motif), session fermée, rien dans l'annuaire ; motif
  dans `SECURITY_AUDIT` (`oidc_access_refused`).

**Lot 2 livré.** `provision-tenant.sh --entra <id_annuaire>` (configuration Entra, machine-to-machine laissé vide, aucun
fichier Keycloak) et guide [ENTRA-ID.md](../guides/ENTRA-ID.md) : application, secret, rôles, affectation, déconnexion,
dépannage.

**Limites.** Un enregistrement d'application par instance (l'application ne peut pas détecter un enregistrement partagé).
`sub` d'Entra dépend de cet enregistrement : le recréer change tous les identifiants, donc droits et assignations à
refaire. Un rôle retiré chez le fournisseur n'a d'effet qu'à la connexion suivante.

**Lot 4 livré : machines et MCP** (`M2mAccessRules`, [ENTRA-ID.md §9](../guides/ENTRA-ID.md)).

- Jetons d'application seulement : `aud` obligatoire, `idtyp=app`, ni `scp` ni `scope`, `azp` dans la liste des clients de
  confiance (obligatoire quel que soit l'environnement), bon annuaire, rôle `API_SERVICE`.
- La liste s'applique dès la validation du jeton, à toutes les routes `/api/m2m/**`. Avec Keycloak, elle reste contrôlée par
  les outils MCP seulement, comme avant.
- Une application Entra pour l'API, distincte de celle de la connexion (recommandé, non détecté par l'instance).
- Inchangé avec Keycloak ; `APP_SECURITY_M2M_AUDIENCE` y devient possible, facultatif.
- Tout client de confiance reste administrateur complet (A3-M2).

**Reste.** Recette sur un vrai annuaire.
