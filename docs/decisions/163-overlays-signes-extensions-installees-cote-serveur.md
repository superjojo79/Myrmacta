# §163 — Overlays signés : extensions installées côté serveur

> **Statut :** ouvert · **Section :** [Points ouverts › Security](section-points-security.md) · issue #200 · [registre](README.md)

**Énoncé.** Une flavor ne dépasse pas ce que BPMN, DMN, templates, JSONata borné et un service externe derrière un connecteur
http-rest (§158) expriment. Un *overlay* lèverait ce plafond par du code signé, installé par un administrateur. L'orientation
du 2026-12-07 (issue #200) retient le WebAssembly, confiné, plutôt que le jar Java. Ce point cadre la décision ; il ne la prend
pas, et ne livre pas de code.

**Précédent à respecter : §89 (LC6, D-SCRIPT-GO = NON).** Le lot « scripts » a été refusé faute de cas que LC2 et un connecteur
Java ne couvrent pas, avec une condition de réouverture : *un cas réel documenté hors de portée de LC2 et d'un connecteur Java au
classpath*. Un overlay WASM est le même moteur d'exécution que LC6 avec un contrat plus large. Sans cas réel, la décision
cohérente est de ne pas le lancer ; l'issue #200 n'en cite aucun.

**Ce que le spike établit** (détail et reproduction : document de travail `docs/ai/2026-12-08-overlays.md`, Chicory 1.7.5) :

- Une boucle infinie est interrompue par `Thread.interrupt()` en moins d'une milliseconde, en interprété comme en AOT, et
  l'instance reste utilisable.
- La mémoire se borne par `withMemoryLimits`, **mais** un module qui déclare 4 Gio d'initial fait un `OutOfMemoryError` à
  l'instanciation si l'on n'a pas mis de limite, et la limite écrase la déclaration en silence : l'import doit refuser un module
  dont la mémoire déclarée dépasse le plafond, avant d'instancier.
- Le confinement tient : un import non fourni fait échouer l'instanciation ; octets hostiles : `MalformedException` seulement ;
  pile bornée.
- Performance : l'interprété est environ 100 fois plus lent que l'AOT (`fib(32)` : 1,5 s contre 15 ms), mais suffit à des
  fonctions courtes ; l'AOT coûte 160 ms à l'instanciation.
- Pas de fuite de classes : 1 000 chargements en AOT d'exécution (même module, 8 modules, 1 000 hashes distincts, API
  `compile(WasmModule)`) laissent le Metaspace à 6,6 Mo après GC ; chaque compilation a son `ClassLoader`, déchargé dès que
  l'instance est libérée. Un contrôle qui garde les instances montre la rétention, la mesure est donc sensible. Limite : modules
  minuscules, un seul fil.
- **Non vérifié** : QuickJS en WASM (donc le JavaScript comme langage d'overlay), la charge concurrente, les appels hôte
  bloquants, JDK 25.

**Constats critiques sur l'orientation du 2026-12-07.**

1. *La signature n'est pas un confinement.* Elle dit qui assume ; seul le WASM limite ce que le code fait. Un overlay Java,
   même « en exception », rend tout le périmètre non confiné : clé de chiffrement des secrets, base du tenant, réseau. Un
   seul overlay Java annule l'argument de sécurité du reste. Recommandation : pas d'overlay Java ; ce qui exige une
   bibliothèque Java entre dans Myrmacta par un connecteur du dépôt, revu comme le reste.
2. *« Le PostgreSQL est partagé entre tenants » ne pose pas le problème annoncé.* Une instance par tenant (n° 13) : le magasin de
   confiance et les overlays sont par instance. Un overlay WASM n'a d'ailleurs aucun accès SQL ; le risque cité ne concerne que
   l'overlay Java.
3. *L'API hôte est la vraie dette.* Le WASM n'enlève pas l'engagement de compatibilité : l'ensemble des fonctions hôtes devient un
   contrat public versionné. La première version doit être minimale (contexte en lecture, résultat, rien d'autre) et refuser par
   défaut tout ce qui n'est pas listé.
4. *Les composants d'écran sont un autre sujet.* Du JavaScript dans la session de l'utilisateur relève d'un modèle de menace
   différent (iframe, CSP) ; à ne pas lier au premier lot.
5. *`requires.overlays` dans la flavor est cohérent* avec « la flavor reste de la donnée » et peut précéder l'overlay : l'import
   vérifierait une dépendance déclarée, avec le même mécanisme que `requires` pour les connecteurs.

**Options pour l'auteur.**

- **A (recommandée)** — ne pas lancer d'overlay tant qu'aucun cas réel ne remplit la condition de §89 ; consigner ce cas là où
  §89 le demande ; garder le spike comme préparation. Coût nul, aucune surface ajoutée.
- **B** — lancer un premier lot WASM seul (pas de Java, pas d'écran) : API hôte v1 minimale, vérification de signature par clé
  publique épinglée par instance, plafonds de mémoire, de temps et de pile, refus des modules déclarant trop de mémoire, un seul
  point d'extension (fonction JSONata ou tâche de service). Prérequis : spike QuickJS et AOT (lot 1), puis revue de sécurité
  indépendante.
- **C** — l'orientation du 2026-12-07 en entier (WASM + Java + écrans). Non recommandée : trois surfaces, dont une non confinée.

**Questions que cette décision ne tranche pas** (à l'auteur) : qui signe ; révocation (liste de clés refusées par instance) ;
licence des overlays tiers au regard de la licence de Myrmacta (§118).

**Impacte (si B ou C) :** nouvelle spec 51, `pom.xml` (dépendances Chicory), allowlist BPMN, import de flavor (`requires.overlays`),
MCP et skills de conception, `LICENSING.md`.
