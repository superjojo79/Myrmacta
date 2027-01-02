# §108 — Tests de mutation (PIT et StrykerJS)

> **Statut :** clos · point de premier niveau · [registre](README.md)

[x] clos (2026-10-27) : profil Maven `mutation` et workflow [`mutation.yml`](../../.github/workflows/mutation.yml).
Complété le 2026-10-28 : frontend (StrykerJS, issue #245) et run complet hebdomadaire.
Complète la [stratégie de test](028-strategie-de-test.md) (§28).

**Constat.** Jacoco mesure ce que les tests exécutent, pas ce qu'ils vérifient. Un pilote PIT 1.30.1 sur tout
`be.myrmacta.domain` (4 328 mutants, 4 cœurs, 18 min) donne une couverture de lignes de 90 % mais un score de mutation
de 78 % : environ 12 points de code exécuté sans être vérifié. Packages les plus faibles : `promotion` (58 %),
`parcours` (62 %), `assistant` (66 %), `signature` (70 %). Trois manques réels relevés :

- `ParcoursCompiler.validateStep` : retirer `allowOnly(...)` ne fait échouer aucun test pour 11 types d'étape (liste
  blanche des paramètres non vérifiée) ;
- `JsonataExpressionEngine` : `++depth[0]` muté en `--depth[0]` survit ; le test de profondeur maximale passe grâce
  à un autre garde-fou (travail ou délai), la borne de profondeur elle-même n'est pas prouvée ;
- `PrecheckLimits` : bornes (`< 1`, `maxCharsPerPiece > maxCharsTotal`) non testées à la limite.

Sur la couche Spring, le coût par mutant est environ six fois plus élevé (`infrastructure.security` : 198 mutants,
6 min) et les mutants des classes `@Configuration` survivent tous, y compris un `SecurityFilterChain` remplacé par
`null` : le contexte de test mis en cache n'exécute pas les méthodes `@Bean` mutées. Ce sont de faux survivants.

**Décision (utilisateur, 2026-10-27).** Tests de mutation PIT hors `./mvnw verify`, dans un profil dédié :

```bash
./mvnw -Pmutation test-compile pitest:mutationCoverage            # périmètre complet, seuil appliqué
./mvnw -Pmutation test-compile pitest:mutationCoverage \
  -Dpit.targetClasses='be.myrmacta.domain.parcours.*' -Dpit.mutationThreshold=0   # ciblé, sans seuil
```

- **Périmètre** (`pit.targetClasses`) : le domaine et les adaptateurs testés sans contexte Spring
  (`infrastructure.expression`, `connector`, `mcp`, `security`, `notification`, `document`, `pdf`, `storage`,
  `precheck`, `assistant`). Les tests sont ceux de tout le périmètre (`pit.targetTests`, même liste écrite en entier :
  une PR surcharge les classes, jamais les tests ; `ExpressionLimits` n'est tué que depuis `infrastructure.expression`),
  hors les tests à contexte Spring, base embarquée ou navigateur. Restent exclues les classes `@Configuration`
  (`SecurityConfig`, `PortalSecurityConfig` : faux survivants) et `McpDesignToolCatalog` (testée seulement sous Spring).
- **Seuil** (`pit.mutationThreshold`) : cliquet à 85 % depuis le 2026-12-04 (voir « Seuils à 85 % » plus bas) ; il était de 76 %. Sur ce périmètre, sous JDK 25 : 7 023 mutants, score
  79,0 %, force des tests 87 %, 23 min sur 4 cœurs ; le seuil est ce score moins 2 points, arrondi par défaut. On le
  remonte quand le score progresse, on ne le baisse pas pour faire passer une PR.
- **CI** ([`mutation.yml`](../../.github/workflows/mutation.yml)) : chaque semaine (dimanche, 02:23 UTC) et à la demande, tout le périmètre
  avec le seuil ; sur une PR, seulement les classes du périmètre modifiées ou dont le test l'est
  (`scripts/mutation-targets.sh`), avec le même seuil bloquant (`pit.mutationThreshold`, sans
  `-Dpit.mutationThreshold=0`). Rapport HTML en artefact, mutants non tués dans le résumé du job
  (`scripts/mutation-summary.py`).

**Extension aux adaptateurs (issue #244, 2026-10-27).** Mesure par package, tests Spring exclus :

| Package | Mutants | Score | Force des tests | Durée |
|---|---|---|---|---|
| `connector` | 1 071 | 79 % | 87 % | 8 min 37 |
| `mcp` | 366 | 87 % | 91 % | 2 min 26 |
| `security` (sans `@Configuration`) | 169 | 89 % | 96 % | 1 min 11 |
| `notification` | 294 | 71 % | 84 % | 1 min 05 |
| `document`, `pdf`, `storage` | 379 | 71 % | 81 % | 1 min 26 |
| `precheck`, `assistant` (sans `McpDesignToolCatalog`) | 187 | 75 % | 82 % | 1 min 42 |
| `signature` — écarté | 99 | 61 % | 71 % | 45 s |

`signature` reste hors périmètre : 9 de ses 17 tests sont à contexte Spring, ses classes non couvertes
(`AfterCommitSignatureOutcomeListener`, tâches planifiées) ne le sont que par eux. `web`, `persistence`, `flowable` et
`config` aussi, faute de tests sans Spring.

**Fréquence (utilisateur, 2026-10-28).** Le run complet, backend et frontend, passe d'une fois par nuit à une fois par
semaine (dimanche, 02:23 UTC), plus le run ciblé de chaque PR et le lancement à la demande.

**Seuil PIT sur les PR (utilisateur, 2026-11-07).** Le job PIT d'une PR applique le même cliquet que le run
hebdomadaire : `pit.mutationThreshold` du `pom` (85 % depuis le 2026-12-04), sur les seules classes mutées. Le forçage
`-Dpit.mutationThreshold=0` est retiré. Une PR qui ne touche que des classes déjà sous ce score échoue, même
sans baisse du score global. Le run local ciblé peut toujours passer `-Dpit.mutationThreshold=0`.

**Seuil Stryker sur les PR (utilisateur, 2026-11-07).** Même règle : le job d'une PR applique `thresholds.break`
(85 % depuis le 2026-12-04) aux fichiers mutés. `STRYKER_NO_BREAK` n'est plus posé en CI ; `--ignoreStatic` reste. Un run local
peut encore passer `STRYKER_NO_BREAK=1`.

**Seuils à 85 % (utilisateur, 2026-12-04).** Les deux seuils passent à 85 %. Frontend : le score mesuré était de
62,8 % (1 930 mutants, mode `--ignoreStatic`) ; des tests de contrat d'API, de stores et de composables l'amènent à
91,77 % (1 945 mutants, run complet comme en CI), `thresholds.break` passe de 53 à 85. Backend : la mesure complète
n'a pas pu aboutir dans le conteneur cloud (les minions se bloquent en fin de run) ; mesure partielle de 85,3 % sur
6 270 mutants, à confirmer par un run complet avant de se fier au seuil. Des packages restent sous 85 %
(`domain.reporting` 68 %, `domain.signature.usecase` 72 %, `domain.promotion.usecase` 75 %) : une PR qui ne touche que
ces classes échouera tant que leurs tests ne sont pas renforcés.

**Frontend (issue #245, utilisateur, 2026-10-28).** StrykerJS 10.1.1 et son lanceur Vitest (Apache-2.0, dépendances
de développement, hors jar), configuration [`frontend/stryker.config.mjs`](../../frontend/stryker.config.mjs) :

```bash
cd frontend && npm run test:mutation                                           # périmètre complet, seuil appliqué
STRYKER_NO_BREAK=1 npx stryker run --ignoreStatic --mutate src/stores/auth.ts  # ciblé local, sans seuil
```

- **Périmètre** : la logique sans rendu, `src/stores`, `src/composables`, `src/api` et `portal` (`.ts` hors specs
  et `portal/main.ts`), écrit une fois (`const scope` de la configuration, lu par
  `scripts/mutation-targets-frontend.sh`). Pilote par zone (4 cœurs) : `stores` 383 mutants en 7 min 25,
  `composables` 339 en 7 min 56, `portal` 175 en 1 min 07, `api` 789 en plus de 12 min ; hors périmètre,
  `dossier`, `templateEditor` et `workflow` (1 555 mutants, environ 1 h 10 estimée) et les `.ts` de `components`
  (logique BPMN, 1 989 mutants, plus de 9 h estimées). Le coût vient du surcoût de chaque relance de spec (jsdom,
  graphe de modules) : les tests eux-mêmes prennent 16 s en tout.
- **Seuil** (`thresholds.break`) : cliquet à 85 % depuis le 2026-12-04 (53 % à l’origine). Premier run complet : 1 686 mutants, score 55,16 %, force des
  tests 68 %, 28 min sur 4 cœurs ; le seuil est ce score moins 2 points, arrondi par défaut.
- **PR** : seuls les fichiers du périmètre modifiés, ou dont la spec l'est (`scripts/mutation-targets-frontend.sh` :
  la source homonyme, sinon les fichiers du périmètre que la spec importe, comme pour `src/api/apiCoverage.spec.ts`),
  avec le même seuil bloquant (`thresholds.break`, 85 %) et `--ignoreStatic`. Le forçage `STRYKER_NO_BREAK=1`
  reste disponible pour un run local. Une PR qui ne touche que des fichiers déjà sous ce score échoue, même
  sans baisse du score global. Une PR qui ne change que l'outillage (configuration
  Stryker ou Vite, dépendances, script) lance le run initial seul (`--dryRunOnly`). Un mutant statique (constante exécutée au chargement du
  module) recharge tout le module ; sur un run ciblé il dépasse le délai et compterait comme tué (`src/api/types.ts` :
  94 % ciblé contre 39 % au run complet). Ignoré, ou « survivant » s'il est aussi couvert test par test : un faux
  survivant reste visible, un faux tué cacherait un vrai trou. Le run complet les garde (78 sur 1 686).
- **Bac à sable** : Stryker exécute les specs dans `frontend/.stryker-tmp/sandbox-*`. Une fixture du backend se lit
  depuis la racine du dépôt (`repoFile` de `frontend/src/test/repoRoot.ts`, premier parent qui contient `pom.xml`),
  jamais par un chemin relatif au répertoire courant.
- **npm** : ajouter une dépendance au frontend demande npm 11 (`npx npm@11 install -D …`) : npm 10.9.2 échoue
  (`Cannot read properties of null (reading 'edgesOut')`) et `--legacy-peer-deps` retire `@bpmn-io/properties-panel`.
  `npm ci` en npm 10.9.2, celui de la CI et du build Maven, accepte le `package-lock.json` produit.
- Résumé du job : `scripts/mutation-summary.py` lit aussi le rapport JSON de Stryker.

**Méthode `uniqueId` exclue (utilisateur, 2026-12-06, PR #193).** `OpenApiContractConverter$Run.uniqueId`
(l.275) a un mutant `negated conditional` sur `for (…; !used.add(candidate); i++)` qui ne termine pas : chaque tour
fabrique un nom nouveau, donc `add` ne renvoie jamais faux. Aucune assertion ne peut le tuer ; un timeout de test
laisse le fil allouer (il n'honore pas l'interruption) et peut faire tomber le minion en `MEMORY_ERROR`. Le mutant
voisin `i++` → `i--` est tué par un test (`a_b`, `a_b_2`, `a_b_3`). PIT 1.30 (`excludedMethods`) ne filtre que le nom
de méthode, pas la classe : le dépôt n'a pas d'autre méthode `uniqueId`. L'exclusion retire donc toute la méthode du
périmètre, tests compris qui continuent de verrouiller les identifiants. `timeoutConstant`, `timeoutFactor` et
`pit.mutationThreshold` ne changent pas.

**Run complet en 4 lots (2027-01-02).** Mesure sur le runner partagé (4 vCPU) : 12 894 mutants, score 90 %, 4 h 21 en
un seul job, au-delà des 90 minutes qui annulaient chaque passage planifié. Le job `full` devient une matrice de 4 lots
calculés par `scripts/mutation-shards.py` (paquets répartis selon la taille des sources), et `full-score` applique
`pit.mutationThreshold` au score des 4 rapports réunis. Un lot sans rapport fait échouer le score. Écarté : un seuil par
lot, qui changerait le sens du cliquet. Sur un runner auto-hébergé unique (`CI_RUNNER`), les lots passent l'un après
l'autre.

**Écarté.** PIT dans `verify` (environ 25 min de plus à chaque build) ; l'infrastructure testée sous Spring (au moins
3 h estimées sur 4 cœurs, faux survivants des classes Spring) ; analyse incrémentale `withHistory` (retirée de PIT
libre, réservée à Arcmutate, commercial). Le seuil bloquant PIT sur les PR, d'abord écarté pour la même raison
(une classe déjà faible ferait échouer la PR), est repris le 2026-11-07, de même que le seuil bloquant Stryker
sur les PR. Frontend : composants `.vue` et logique BPMN (coût) ; Stryker en place (`inPlace`, un run
interrompu laisse des fichiers mutés) ; analyse incrémentale de Stryker sur les PR.

**Suites.** Tuer les mutants des trois manques ci-dessus : issues
[#241](https://github.com/superjojo79/FlowForge/issues/241) (bornes JSONata),
[#242](https://github.com/superjojo79/FlowForge/issues/242) (liste blanche du compilateur de parcours) et
[#243](https://github.com/superjojo79/FlowForge/issues/243) (`PrecheckLimits`). Étendre le périmètre aux adaptateurs
testés sans Spring : [#244](https://github.com/superjojo79/FlowForge/issues/244), fait. StrykerJS pour le frontend :
[#245](https://github.com/superjojo79/FlowForge/issues/245), fait.
