# §162 — Fonctions de date et de durée du JSONata borné

> **Statut :** clos · point de premier niveau · [registre](README.md)

Clos le 2026-12-08. Comportement : [spec 40](../specs/40-langage-expression-metier.md) § « Implémentation — fonctions de
date » ; guide de conception BPMN, liste blanche des fonctions.

**Constat.** La liste blanche n'offrait que `$toMillis` et `$fromMillis`, sans format ni fuseau, et rien pour ajouter une
durée à une échéance. Surtout, la bibliothèque `jsonata` JavaScript 2.3.1 et le port Java 0.9.11 (celui du serveur) se
comportent déjà différemment sur ces deux fonctions : `$toMillis("2026-02-30")` donne le 2 mars en JavaScript et le
28 février en Java ; `2026-13-01` ou `T25:00:00Z` donnent un résultat absent en JavaScript et une erreur en Java ;
`T24:00:00Z` est accepté d'un côté seulement ; `$fromMillis(9e15)` rend un texte `0NaN-NaN-…` en JavaScript. Une règle
évaluée côté client (éditeur, aperçu) et côté serveur ne doit pas router différemment.

**D-EXPR-DATE** — sémantique stricte, écrite une fois, implémentée deux fois et vérifiée sur une batterie de cas commune :

1. **Deux types de texte.** La *date civile* `AAAA-MM-JJ` (sans heure ni fuseau) et l'*instant*
   `AAAA-MM-JJThh:mm[:ss[.f{1,9}]](Z|±hh:mm)` (décalage obligatoire). Années 0000 à 9999 ; `T` et `Z` en majuscules ; ni
   `24:00`, ni seconde intercalaire, ni jour inexistant.
2. **Fuseaux : UTC et décalages fixes `±hh:mm` (au plus ±14:00), jamais de nom IANA.** Un nom dépend de la version de
   tzdata de chaque environnement et des heures inexistantes ou doublées au changement d'heure.
3. **Fonctions** (bornes et sémantique dans la spec) : `$toMillis`, `$fromMillis` (remplacées par des versions strictes),
   `$date`, `$dateAdd`, `$dateSub`, `$dateDiff`, `$dateTrunc`, `$dayOfWeek`, `$durationMillis`.
4. **Durées ISO 8601** `P[nY][nM][nW][nD][T[nH][nM][n[.fff]S]]`, entiers de 0 à 100 000. Années et mois d'abord, avec
   écrêtage au dernier jour du mois (31 janvier + `P1M` = 28 février), puis semaines et jours, puis la partie horaire en
   durée exacte. Une durée avec partie horaire ne s'applique pas à une date.
5. **Erreur, jamais de résultat absent silencieux**, sauf un premier argument absent ou `null` (résultat absent, comme
   `$ascii`). Messages en gabarit fixe `$fonction: …`, sans valeur de donnée, identiques en Java et en JavaScript.
6. **Resserrement de `$toMillis` et `$fromMillis`** : un texte sans décalage, en minuscules, sans heure, un jour inexistant
   (30 février), `24:00` et `null` explicite en argument sont désormais des erreurs ou un résultat absent défini, au lieu
   de résultats qui diffèrent selon la bibliothèque ; `$fromMillis` refuse un nombre non entier ou hors des années 0000
   à 9999. Rupture annoncée ; aucune flavor du dépôt n'est concernée.
7. **Parité.** La batterie `src/test/resources/expression/date-cases.json` est lue par `JsonDatesCasesTest` (Java) et par
   `frontend/src/expression/jsonDates.spec.ts` (JavaScript, avec `jsonata` 2.3.1 en dépendance de développement). Un oracle
   `java.time` indépendant rejoue des tirages pseudo-aléatoires (`JsonDatesOracleTest`).

Écarté : un nom de fuseau IANA (liste blanche ou libre), les formats libres `[Y0001]` (déjà refusés), `$now()`
(l'horloge reste la valeur `now`), les jours ouvrables (calendrier de l'organisation, pas une fonction pure), un type
« date » implicite en minuit UTC (les échéances au jour près glisseraient dès qu'un décalage entre en jeu).

**Impacte :** `JsonataExpressionEngine`, `JsonDates`, `frontend/src/expression/jsonDates.ts`, spec 40, guide de conception
BPMN, skill `myrmacta-design-expressions`.
