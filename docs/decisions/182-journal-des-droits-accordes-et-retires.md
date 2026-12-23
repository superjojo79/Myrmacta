# §182 — Journal des droits accordés et retirés

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Décision (2026-12-23, l'auteur).** Tout droit donné ou retiré sur un type de dossier, à une personne ou à un groupe
([§180](180-acces-aux-types-de-dossier-par-groupe.md)), est écrit dans le journal `SECURITY_AUDIT`, avec son auteur. La
composition d'un groupe donnant des droits, elle l'est aussi.

| Événement | Champs |
|---|---|
| `access_right_changed` | `actor`, `dossierType`, `subjectKind` (`user`, `group`), `subject`, `from`, `to` (`VIEW`, `EDIT`, `none`) |
| `user_group_changed` | `actor`, `group`, `change` (`member_added`, `member_removed`, `responsible_added`, `responsible_removed`), `subject` |
| `user_group_idp_changed` | `actor`, `group`, `from`, `to` |
| `user_group_deleted` | `actor`, `group` |

- **Où.** Dans les adaptateurs de persistance des trois tables, passage commun à l'écran, à l'API et à l'import d'un
  bundle : une nouvelle voie d'écriture est tracée sans rien ajouter.
- **Seuls les changements effectifs**, après la validation de la transaction. Accorder le droit déjà en place ou retirer un
  droit absent n'écrit rien ; les tentatives refusées restent celles de `access_denied`.
- **Suppression d'un groupe.** Les droits emportés en cascade sont écrits un à un, avec les membres et responsables.
- **Valeurs.** `actor` est le `sub` du jeton (`system` hors requête). Les valeurs saisies sont neutralisées (espaces,
  contrôles et `=` remplacés) et bornées à 256 caractères.

**Limites assumées.**

- **Ce n'est pas un historique consultable dans l'application.** La conservation, l'intégrité et la recherche dépendent de
  la collecte des journaux par l'exploitant. Répondre à « qui avait accès le 3 mars ? » demande de rejouer le journal.
- **Annuaire (IdP).** L'ajout ou le retrait d'une personne dans un groupe de l'IdP se trace dans l'IdP, pas ici.
- **Rien d'antérieur** à cette version n'est reconstitué.
- **Hors périmètre** : rôles globaux (donnés par l'IdP) et accès aux interfaces applicatives (§169, qui ne journalise que
  le nombre de groupes).

**Protection des données et IA Act.** Le journal contient des identifiants de personnes (RGPD, art. 5 et 32) : l'exploitant
fixe sa durée de conservation et en restreint la lecture. Aucune donnée de dossier n'y figure. Aucun système d'IA n'est en
jeu.
