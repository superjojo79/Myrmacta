---
name: myrmacta-design-organisation
description: Concevoir l'organisation autour d'une solution Myrmacta : groupes et assignation, rôles et ACL, échéances et calendrier, rétention, SLA. À utiliser pour savoir qui voit et traite quoi, et ce qu'un humain doit configurer à la main.
---

Cible : Myrmacta 0.1.x, serveur MCP `myrmacta` 0.1.x (tools, resources et prompts).

# Concevoir l'organisation

Une grande partie de cette configuration **ne passe pas par MCP** : elle s'applique depuis l'écran d'admin ou d'import. Le livrable est donc
une spécification claire des étapes manuelles.

## Méthode

1. **Acteurs → groupes** : un groupe par file de travail (par exemple tri, comptabilité, direction). Un groupe local est créé dans
   Myrmacta ; il peut reprendre un groupe de l'identité (`idpGroup`, paramétrable par environnement). Un **responsable** désigné par groupe
   (Admin → Groupes) confie à une personne les tâches de son groupe. Membres et responsables ne se transportent pas.
2. **Assignation** : à l'exécution, par la brique de routage ou une réaffectation ; un `candidateGroups` littéral reste accepté dans le
   BPMN. Jamais par expression.
3. **Droits par type de dossier** : qui voit (`VIEW`), qui édite (`EDIT`), accordés de préférence **à un groupe** (Admin → Types de dossier →
   Accès des groupes) plutôt que personne par personne. Un `candidateGroups` ne donne aucun droit : chaque groupe d'étape a besoin de son
   accès. Moindre privilège (RGPD, art. 25) ; composer un groupe qui a un accès revient à accorder cet accès. Les droits ne voyagent pas
   dans le bundle : les lister dans les étapes manuelles.
4. **Échéances** : un champ `DATE` du type + un réglage (rappel en jours avant terme, groupe d'escalade). Pour une course « traité ou
   échu » dans un process, la brique « Calculer une échéance » et un minuteur en bordure de tâche.
5. **Calendrier** : jours ouvrables et fériés du tenant (artefact `calendar/<tenant>.json`) :
   `{"zoneId":"Europe/Brussels","weekend":"SATURDAY_SUNDAY","entries":[{"start":"2026-12-25","end":"2026-12-25","nature":"CLOSED","label":"Noël"}],"sources":[]}`.
   `weekend` : `SATURDAY_SUNDAY` (défaut), `FRIDAY_SATURDAY` ou `SUNDAY_ONLY` ; `nature` : `CLOSED` ou `OPEN` (jour ouvré forcé). Sans ce fichier, le calendrier
   par défaut est UTC, samedi et dimanche, sans férié : à fournir dès qu'un délai ou un rappel est `OUVRABLE`.
6. **Rétention et SLA** : réglages du tenant et du type, hors `define_dossier_type`.

## Checklist manuelle (livrable du skill)

Produire, pour la flavor, la liste `manual-steps` : une ligne par geste humain, avec **le chemin d'écran** (par exemple « Admin → Groupes : créer
COMPTA et y ajouter ses membres », « Admin → Connecteurs : saisir le secret de SIRH », « Admin → Brouillons à publier : publier le process »). Ne jamais écrire
qu'un groupe, une ACL ou un réglage du tenant est « configuré » : il est **à faire**.

## Ce qu'une flavor porte, et ce qu'elle ne porte pas

Porte : groupes (sans membres), échéances, calendrier, workflows « réponse », parcours.
Ne porte pas : membres et responsables des groupes, ACL (personnes et groupes), réglages du tenant (rétention, alertes SLA, webhooks), secrets. Les lister dans `manual-steps`.
