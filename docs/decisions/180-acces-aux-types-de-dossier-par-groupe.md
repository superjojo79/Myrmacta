# §180 — Accès à un type de dossier par groupe

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-23, l'auteur).** Un droit `VIEW` ou `EDIT` sur un type de dossier s'accorde aussi à un **groupe
d'utilisateurs** ([§114](114-groupes-d-utilisateurs-et-assignation-par-groupe.md)). Les membres d'un groupe traitent ses
tâches sans droit personnel sur le type. Cela complète la décision n° 20, qui ne connaissait que l'utilisateur.

- **Droits effectifs.** Union des droits personnels et de ceux des groupes ; il n'existe pas de droit négatif. Les rôles
  globaux (`TENANT_ADMIN`, `WORKFLOW_ADMIN`, `API_SERVICE`) ne changent pas.
- **Une seule voie de lecture.** `DossierTypeRights` sert la policy, la recherche, la liste des types, les rapports SLA,
  les compteurs et les exports BI. Aucun lecteur ne consulte les seuls droits personnels.
- **Stockage.** Table `dossier_type_group_acl` (changeSet 066), liée à `user_group` avec suppression en cascade : supprimer
  un groupe retire ses droits, et un groupe recréé avec le même code n'en hérite pas.
- **Administration.** `TENANT_ADMIN` seul : `GET`/`POST /api/dossier-types/{code}/group-acl`, `DELETE …/{groupCode}`,
  section « Accès des groupes » de l'écran des types. Comme les droits personnels, ils ne voyagent pas dans un bundle.

**Conséquences assumées.**

- **Groupes de l'IdP : le retrait n'est pas immédiat.** L'appartenance par `idpGroup` est celle de la **dernière
  connexion** (§114). Une personne retirée du groupe dans l'annuaire garde l'accès jusqu'à sa connexion suivante. Pour
  couper l'accès sans attendre : désactiver le compte dans l'IdP (l'effet suit l'expiration de la session ou du jeton),
  ou retirer le droit au groupe. Un membre listé perd l'accès à la requête suivante.
- **Enregistrement de connexion en échec.** Si l'annuaire ne peut pas être écrit à la connexion, celle-ci réussit quand
  même et les groupes d'IdP de la connexion précédente continuent de compter (journal : `event=known_user_record_failed`).
- **Composer un groupe donne des droits.** Ajouter un membre, ou changer son `idpGroup` à l'écran, étend désormais
  l'accès aux dossiers ; les deux restent réservés au `TENANT_ADMIN`. L'import d'un bundle n'étend aucun accès : il garde
  le `idpGroup` d'un groupe existant, et un groupe qu'il crée n'a ni membre listé ni droit.
- **Coût.** L'appartenance n'est lue que si le droit personnel ne suffit pas, et seulement pour les groupes qui ont le
  droit demandé sur le type.
- **Trace d'audit** des octrois et retraits : ajoutée ensuite, [§182](182-journal-des-droits-accordes-et-retires.md).

**Protection des données.** Aucune donnée personnelle nouvelle : la table associe un type à un code de groupe. L'accès par
groupe aide à tenir le moindre privilège (RGPD, art. 25 et 32) ; la revue des membres reste à la charge de l'organisation.
