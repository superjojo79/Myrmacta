# Langage d'expression métier borné (LC2)

> **Statut : livré (TODO §75, 2026-09-30)** — décisions D-EXPR-* tranchées, voir `docs/decisions/roadmap-2026/DECISIONS.md` et
> [`docs/ai/design/2026-09-30-feature-lc2-langage-expression-metier.md`](https://github.com/superjojo79/FlowForge/blob/e91aa7b0f1d781e02e8418a72da40cf6b027d9ce/docs/ai/design/2026-09-30-feature-lc2-langage-expression-metier.md). *(Ancien statut : première analyse du 2026-09-28,
> aucune décision technique tranchée.)* Sous-lot
> **LC2** `langage-expression-metier` de la couche low-code (D0 = C,
> [31](31-positionnement-produit.md), rang 2). Prérequis des champs calculés de D1
> ([32](32-modele-champs-enrichi.md)), du mapping D3b ([34](34-integrations-entreprise.md)) et
> de LC5. À affiner en `dev-lifecycle` Phase 1.

---

## 1. Constat vérifié (`main` @ `e3985fe`)

| Élément | Constat | Preuve |
|---|---|---|
| Conditions BPMN | JUEL, restreint à une grammaire sûre : littéraux, comparaisons, identifiants nus (pas de point, pas d'appel) | §57 H1, `FlowableBpmnParserAdapter` |
| Autres surfaces UEL | Toutes refusées sauf `delegateExpression` allowlistée et `conditionExpression` revalidée ; `language` / `scriptFormat` refusés | §69, `BpmnExpressionSurfaceScanner` |
| DMN | Cellules en JUEL (Flowable n'implémente pas FEEL), allowlist stricte ; `inputExpression` = identifiant nu | §61, `FlowableDmnParserAdapter` |
| Templates | Évaluateur allowlist Thymeleaf (`#vars`, `#dates`, `#numbers`, `#strings`, `#lists` + chemins du modèle) | §40, `SafeThymeleafExpressionSupport` |
| Champs du dossier dans une condition | `${dossierFields.x}` **interdit** (le point est refusé) | §69, `docs/guides/GUIDE-CONCEPTION-BPMN.md` |
| Moteurs de script | Aucun sur le classpath (459 jars vérifiés) | §69 |

**Lecture :** la sécurité a été obtenue en **retirant** de l'expressivité à JUEL. Il n'existe
aucun moyen sûr d'exprimer `montant > 5000 et pays = "FR"` sur les champs du dossier, ni un calcul,
ni un mapping de JSON.

## 2. Objectif

Un langage **non Turing-complet ou borné**, sans accès au serveur, évalué **hors JUEL**, pour :

1. conditions de passerelle et règles de visibilité / obligation ;
2. **champs calculés** (D1) ;
3. **mapping** d'une réponse de connecteur vers les champs du dossier (D3b).

## 3. Options

| Option | Licence | Forces | Limites |
|---|---|---|---|
| **JSONata** (portages Java, p. ex. dashjoin, IBM JSONata4Java) | Apache 2.0 | Conçu pour transformer du JSON ; couvre les trois usages | Bornage temps / profondeur à vérifier selon le portage |
| **CEL** (`cel-java`) | Apache 2.0 | Coût d'évaluation borné par conception, typage | Faible pour transformer du JSON (mapping) |
| FEEL (moteur séparé) | Apache 2.0 | Standard DMN | Flowable l'évalue en JUEL : deux sémantiques voisines, source de confusion |

**Recommandation (à trancher) : JSONata**, sous réserve du bornage vérifié en Phase 1.

## 4. Périmètre à poser (Phase 1)

- **Où s'évalue l'expression** : dans le domaine (port d'évaluation) ou dans un delegate dédié
  ajouté à `AllowedBpmnDelegates`. Jamais dans une `conditionExpression` libre : une condition
  LC2 produit une variable que la passerelle compare avec la grammaire sûre existante.
- **Contexte exposé** : champs du dossier (valeurs masquées si `sensitive` ?), `connectorResult`,
  variables de process allowlistées.
- **Bornes** : temps, profondeur, taille du résultat — identiques en évaluation à blanc et en
  exécution réelle.
- **Validation statique** : syntaxe et existence des champs référencés sur le type.
- **Éditeur** : saisie avec autocomplétion des champs (LC1 / Monaco).

## 5. Exposition MCP

`validate_expression` et `evaluate_expression` (contexte d'exemple fourni, sans effet de bord),
bornés comme l'exécution réelle ; les expressions s'écrivent via les tools qui les portent
(`define_dossier_type`, brique de mapping). Voir [46](46-exposition-mcp-couche-low-code.md) §4.

## 6. Risques

- Réintroduire une surface d'injection si l'expression est un jour concaténée dans du JUEL :
  règle ArchUnit ou test garantissant qu'elle ne l'est jamais.
- DoS par expression coûteuse : bornes obligatoires.
- Deux langages (JUEL restreint et LC2) à expliquer aux concepteurs.

## 7. Décisions à trancher

1. **D-EXPR-LANGUAGE** — JSONata ou CEL (portage et version).
2. **D-EXPR-EVAL-SITE** — port domaine ou delegate dédié.
3. **D-EXPR-CONTEXT** — données accessibles, traitement des champs sensibles.
4. **D-EXPR-LIMITS** — valeurs des bornes.

## 8. Documentation impactée

`docs/guides/GUIDE-CONCEPTION-BPMN.md` (nouvelle syntaxe), `docs/guides/GUIDE-UTILISATEUR.md` (champs calculés),
`05-workflow-engine.md`.

## Implémentation — `$ascii` (TODO §134, D-EXPR-ASCII)

`$ascii(texte)` normalise une chaîne pour un identifiant : décomposition NFD, marques combinatoires retirées,
translittération `ß`→`ss`, `æ`→`ae`, `œ`→`oe`, `ø`→`o`, `ł`→`l`, minuscules, puis seuls les caractères
`[a-z0-9.-]` sont conservés. `null` reste absent ; autre type refusé. Un résultat vide est une erreur (pas de login
envoyé). Pas de regex. L'exemple onboarding l'utilise pour le login IAM (`evandenbroeck`).

## Implémentation — fonctions de date (TODO §162, D-EXPR-DATE)

Sémantique stricte, identique en Java (`JsonDates`) et en JavaScript (`frontend/src/expression/jsonDates.ts`), vérifiée sur
la batterie commune `src/test/resources/expression/date-cases.json`.

**Formats.** *Date* `AAAA-MM-JJ` (sans fuseau). *Instant* `AAAA-MM-JJThh:mm[:ss[.f{1,9}]](Z|±hh:mm)` : décalage
obligatoire et au plus ±14:00, fraction tronquée à la milliseconde. Années 0000 à 9999. Refusés : `24:00`, `:60`, jour
inexistant, minuscules, espaces, chiffres non ASCII, nom de fuseau.
Sortie d'un instant : toujours `AAAA-MM-JJThh:mm:ss.SSSZ` (UTC). Deux sorties se comparent donc comme du texte, mais pas avec
`now` ni une entrée sans millisecondes (`…:00Z` ≠ `…:00.000Z`) : comparer par `$toMillis(a) < $toMillis(b)`.

| Fonction | Rôle |
|---|---|
| `$toMillis(instant)` | millisecondes depuis l'époque ; une date seule est refusée |
| `$fromMillis(ms)` | instant UTC ; entier entre -62167219200000 et 253402300799999 |
| `$date(x [, décalage])` | date civile d'un instant (dans le décalage, `Z` par défaut, erreur hors années 0000 à 9999) ; une date est rendue telle quelle |
| `$dateAdd(x, durée [, décalage])`, `$dateSub(…)` | ajoute ou retranche une durée ; le résultat a le type de `x` |
| `$dateDiff(a, b [, unité [, décalage]])` | `b − a` en unités entières, tronqué vers zéro ; `a` et `b` du même type |
| `$dateTrunc(x, unité [, décalage])` | début du jour (`d`), du mois (`M`) ou de l'année (`y`) |
| `$dayOfWeek(x [, décalage])` | 1 (lundi) à 7 (dimanche) |
| `$durationMillis(durée)` | durée exacte en ms ; refuse années et mois |

**Durées.** `P[nY][nM][nW][nD][T[nH][nM][n[.fff]S]]`, dans cet ordre, entiers de 0 à 100 000 (la seconde accepte 1 à 3
décimales), au moins un élément. Ni signe, ni fraction ailleurs, ni minuscules. Années et mois s'appliquent d'abord, avec
écrêtage au dernier jour du mois, puis semaines et jours dans le calendrier du décalage, puis la partie horaire en durée
exacte. Sur une date, une partie horaire non nulle est une erreur.

**Unités de `$dateDiff`.** `ms`, `s`, `min`, `h`, `d` (24 h exactes sur des instants), `M`, `y`. Mois et années comptent le
plus grand nombre entier n tel que `a + n unités ≤ b` au sens de `$dateAdd` (donc 31 janvier → 28 février = 1 mois) ; le
calcul se fait dans le décalage donné. Si `b < a`, le résultat est l'opposé de `$dateDiff(b, a)` (symétrie, pas l'inverse de `$dateSub`). Sur des dates, seules `d`, `M`, `y` existent (défaut `d`) ; sur des instants, le
défaut est `ms`.

**Erreurs.** Gabarits fixes `$fonction: …` sans valeur de donnée (par exemple `$dateAdd: argument 2 is not a valid
duration`, `$dateDiff: argument 3 is not a valid unit`, `$dateAdd: result out of range (years 0000 to 9999)`). Un premier
argument absent ou `null` donne un résultat absent ; un autre argument obligatoire absent est une erreur. Un décalage
donné avec une date, ou plus d'arguments que prévu, est une erreur.

**Rupture annoncée.** `$toMillis` et `$fromMillis` sont plus stricts qu'avant (voir §162). Aucun format libre :
`$toMillis(texte, format)` et `$fromMillis(ms, format)` restent refusés.
