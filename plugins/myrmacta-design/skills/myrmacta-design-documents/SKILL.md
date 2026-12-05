---
name: myrmacta-design-documents
description: Concevoir les documents générés (PDF depuis templates HTML, variantes, langues) et les gabarits de notification d'une solution Myrmacta, avec aperçu avant activation. À utiliser pour courriers, décisions, accusés de réception.
---

Cible : Myrmacta 0.1.x, serveur MCP `myrmacta` 0.1.x (tools, resources et prompts).

# Concevoir documents et notifications

## Documents (PDF)

1. Identifier chaque document produit par le process : clé, variante, langue, déclencheur (brique « Générer un document » puis « Rattacher »).
2. Écrire le template **HTML** avec les seules expressions de la liste blanche des templates (pas de SpEL libre). Variables : champs
   **non sensibles** du dossier et variables du process.
3. `define_document_template` crée une version **brouillon** ; `preview_document` rend l'aperçu (HTML ou PDF) sur un dossier d'exemple.
4. Associer la clé au type de dossier (`documentTemplateKeys` de `define_dossier_type`, liste complète).
5. Un humain active la version. Le BPMN qui la référence signale `inactiveReferences` tant qu'elle reste brouillon.

## Notifications

1. Un gabarit par message : objet, corps texte, corps HTML facultatif, langue, variante. `define_notification_template` en brouillon,
   `preview_notification_template` pour l'aperçu.
   Syntaxe : objet et corps texte `[[${dossier.fields.employeNom}]]`, `[[${dossier.reference}]]`, `[[${variables.langue}]]` ; corps HTML `th:text="${…}"`.
   Pas de comparaison, d'opérateur ni d'appel dans les accolades. Rendu **strict** : une propriété absente ou nulle fait échouer l'envoi (calculer une valeur
   par défaut en amont). Une langue = un fichier `clé._.fr.json`, `clé._.en.json` (variante vide = `_`), mêmes clés dans les deux langues.
2. Dans le BPMN : brique « Notifier » avec `notificationTemplate` (canal e-mail, destinataire `notificationTo`).
3. Message automatique à un tiers : n'envoyer que vers une adresse **attestée** (pas d'accusé vers un expéditeur non vérifié).

## Pièges

- Un template ne reçoit pas les champs `sensitive`.
- La feuille de style par défaut du PDF s'applique ; ne la répéter que pour la changer.
- Export MCP : le corps des templates n'est jamais renvoyé ; les porter par l'export ZIP de l'écran d'admin.
