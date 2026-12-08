---
name: myrmacta-design-expressions
description: Écrire et vérifier les expressions métier de Myrmacta (JSONata borné) : conditions, calculs, requêtes de connecteur, mappings. À utiliser pour toute formule ; distingue les deux langages (JSONata métier, UEL des passerelles).
---

Cible : Myrmacta 0.1.x, serveur MCP `myrmacta` 0.1.x (tools, resources et prompts).

# Expressions métier

Référence complète et à jour : resource `myrmacta://reference/expressions`. Ce skill donne la méthode.

## Deux langages, ne pas les mélanger

- **JSONata borné** : dans `flowable:formula`, champs calculés, règles de champ, `flowable:connectorRequest`, mappings de réponse.
- **UEL restreint** : seulement la condition d'une passerelle, avec un opérateur : `${fortEnjeu == true}`.

Une condition de passerelle ne contient ni point ni parenthèse : `${decision == 'OK'}` (variable nue), jamais `${variables.decision == 'OK'}`.
Schéma habituel : une brique « Évaluer une expression » écrit le résultat dans une variable, la passerelle la compare.

## Méthode

1. Écrire l'expression avec **les seules racines** `dossier`, `connectorResult`, `variables`, `now`.
2. Donner une **valeur par défaut** à tout chemin qui peut manquer (`$exists(x) ? x : 0`) : un chemin absent fait échouer la tâche.
3. `validate_expression`, puis `evaluate_expression` avec un contexte d'exemple **que vous construisez** (rien du tenant n'est lu).
   Tester au moins : un cas nominal, un cas limite, un champ absent.
4. Ne copier aucun champ `sensitive` : ils ne sont pas exposés.

## Pièges

- Pas de regex, ni `$eval`, ni `$now()` (utiliser `now`), ni `${…}` dans une formule.
- Dates : texte `AAAA-MM-JJ` ou instant avec décalage (`…Z`, `…+01:00`), sans nom de fuseau ; `$dateAdd`, `$dateSub`, `$dateDiff`, `$dateTrunc`, `$dayOfWeek`, `$date`, `$durationMillis` (durées ISO 8601, `P30D`, `PT36H`). Une date invalide est une erreur ; n'utilisez pas de format libre.
- Un montant est un texte décimal : `$number(...)`.
- Bornes : 2 000 caractères, 250 ms, 64 Ko de résultat. Une formule qui s'en approche se découpe en plusieurs briques ou passe en table DMN.
- Une règle à plus de deux branches : table de décision (skill `myrmacta-design-dmn`), pas une cascade de conditions.
