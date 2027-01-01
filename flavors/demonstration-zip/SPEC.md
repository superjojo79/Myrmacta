# Spécification — démonstration ZIP

## Objet

Démontrer une extraction de pièces sans service externe et sans code Java ajouté à l'exécution de la
flavor. La flavor reste de la donnée : BPMN, DMN, type de dossier, connecteur, statuts et interface.
Le seul code exécuté par la flavor est l'overlay WebAssembly `zip-reader`, installé et signé par
l'opérateur. Le volet hôte de l'issue #330 fournit la reprise des dépôts ; cette branche ne le réécrit
pas.

Le contrat d'installation et d'appel est celui de [la spec 51 des overlays](../../docs/specs/51-overlays.md).
Aucune clé privée ni signature de démonstration n'est versionnée.

## Parcours BPMN

1. Le processus déclare la variable de démarrage requise `zipBase64` avec
   `<flowable:startVariable name="zipBase64" label="Contenu base64 du ZIP" required="true"/>`. Le dossier
   est d'abord passé de `DRAFT` à `OUVERT`, puis l'utilisateur choisit « Démarrer un workflow »
   `demonstrationZip` et colle la base64.
2. Le démarrage fournit la variable au processus et le dossier passe `EN_COURS`. La tâche
   `utDepot` (« Fournir le ZIP en base64 ») se complète ensuite sans variable : elle ne sert pas de
   second formulaire de dépôt.
3. `stockerZip` appelle `DOCS` (`STORE`) avec `zipBase64` et `contentType=application/zip`. L'appel est
   fait dans le contexte du dossier : le connecteur enregistre donc la référence pour ce dossier.
4. `memoriserRef` copie `connectorResult.storageRef` dans `zipStorageRef`. `lireZip` appelle ensuite
   `DOCS` (`RETRIEVE`) pour cette référence. Le connecteur refuse toute référence qu'il n'a pas
   lui-même stockée pour ce dossier et rend `connectorResult.content` en base64.
5. `extractionZip` appelle l'overlay littéral `zip-reader` avec l'expression `connectorResult.content`.
   Le délégué sérialise la chaîne en JSON ; l'overlay accepte cette enveloppe de chaîne base64.
6. Après `"ok":true`, le volet hôte #330 reprend les dépôts comme `ATTACHMENT` non classés du dossier
   désigné par `dossierId`, avant la suite du processus. La reprise est tout ou rien ; un rejeu du job
   ne duplique pas les pièces.
7. Si `extractionOk` est faux, le processus pose `REFUS_EXTRACTION` et conserve l'archive. Sinon, il
   supprime l'archive stockée, lit `typeLot`, exécute la DMN et pose `EXTRAIT` (`STANDARD`) ou
   `A_VERIFIER` (autre valeur).

`extraction` contient le texte JSON du résultat et `extractionOk` le booléen dérivé de `"ok":true`.
Le résultat détaillé n'est pas une variable métier structurée : l'écran le présente comme du JSON.
Les appels externes (connecteur et overlay) sont asynchrones. Un incident technique reste un job
rejouable ; un refus métier de l'overlay est un résultat normal.

## Entrée de l'overlay

Deux formes sont acceptées :

- octets bruts du ZIP, commençant par `PK`, pour les tests directs ;
- chaîne JSON base64, celle que produit le chemin BPMN ci-dessus.

Une enveloppe JSON n'est pas un objet : c'est une chaîne. Les espaces et retours à la ligne dans le
base64 ne sont pas acceptés.

### Plafonds directs et plafonds du BPMN

| Chemin | Borne effective |
|---|---|
| variable de démarrage `zipBase64` | 4 000 caractères, soit au plus 3 000 octets décodés, moins avec padding |
| connecteur `DOCS` | 5 Mio par contenu par défaut (`maxContentSize`), donc non atteignable via cette variable |
| enveloppe JSON/base64 du module | 12 Mio en invocation directe runtime/ABI |
| ZIP décodé par le module | 8 Mio en invocation directe runtime/ABI |
| résultat conservé par le délégué hôte | 64 Kio |
| manifeste d'appel | 2 048 pages (128 Mio), 5 000 ms, 12 Mio d'entrée, 512 dépôts, 40 Mio de dépôts |

Les plafonds du module et du manifeste restent nécessaires aux tests directs. Ils ne doivent pas être
présentés comme la capacité du parcours BPMN : celle-ci est d'abord bornée par les 4 000 caractères de
`zipBase64`.

## Contrôles avant tout dépôt

| Objet | Borne |
|---|---|
| entrées de l'archive | 200 |
| entrée décompressée ordinaire | 16 Mio |
| fichier JSON de métadonnées | 1 Mio, objet JSON valide |
| total décompressé, déclaré puis relu | 32 Mio |
| texte extrait DOCX ou PDF | 4 Mio par document |
| XML `word/document.xml` | 8 Mio |
| PDF | 200 pages, 8 Mio par flux, 32 Mio de flux au total |
| image PNG/JPEG | 10 000 px par côté, 40 Mpx |
| dépôts rendus | 512 et 40 Mio au total |
| résultat JSON | 64 Kio |

Les tailles déclarées et réelles sont contrôlées. Si la lecture bornée obtient une taille différente de
celle annoncée par l'entrée, le module rend `ZIP_BOMB` avec le message « taille réelle d'une entrée
différente de sa taille déclarée ». Le corpus `bomb-lying.zip` annonce ainsi 1 024 octets pour
2 Mio réellement stockés. Un ratio de compression supérieur à 200 est refusé au-delà de 1 Mio déclaré.
Une entrée exactement à une borne est acceptée.

Types admis : JSON de métadonnées (au moins un requis), PNG, JPEG, DOCX et PDF. Tout autre type rend
`ZIP_UNEXPECTED_TYPE`. Les métadonnées sont déposées telles quelles. Les images sont déposées avec
leur largeur, hauteur, surface et un EXIF limité à quelques champs ; seule la présence de GPS est
signalée, jamais les coordonnées.

Les erreurs métier rendent `{"ok":false,"code":...,"message":...}` et aucun dépôt. Toutes les pièces
sont préparées en mémoire ; `env.put` n'est appelé qu'après validation et sérialisation complètes.
L'hôte reste maître du tout-ou-rien et d'un éventuel `DEPOSIT_REFUSED`.

### Noms de dépôt : parité avec l'hôte

`safe_deposit_name` reproduit `OverlayNames` :

- 200 unités UTF-16 au plus pour le nom complet et 100 par segment, comme `String.length()` ;
- pas de `\`, `:`, segment vide, `.`, `..`, ni segment terminé par un point ou une espace ;
- refus des catégories Cc, Cf, Zl, Zp, Cn, Cs et Co. La table Rust est générée depuis le JDK par
  `gen_unicode_ranges.java` (`src/unicode_ranges.rs`), pas estimée depuis une autre base Unicode ;
- clé de collision NFC puis minuscules, et reproduction de `DepositNameSet` pour les doublons et les
  collisions de préfixe `a` / `a/b`, dans les deux ordres.

Les noms sources et les noms `text/<nom>.txt` générés sont réservés avant la lecture. Un nom généré
trop long rend `ZIP_SLIP` ; une collision avec une entrée ou un autre texte généré rend
`ZIP_DUPLICATE`.

Différences résiduelles assumées : la table est celle du JDK 25.0.5.1 et doit être régénérée après un
changement de JDK. La catégorie `SURROGATE` ne peut pas apparaître dans une `String` Rust UTF-8 valide ;
les noms ZIP qui ne se décodent pas en UTF-8 sont refusés. Enfin, les minuscules Rust sont appliquées
par caractère : un cas contextuel de `String.toLowerCase` comme le sigma final grec peut produire une
clé différente. Le contrôle hôte reste l'autorité finale et refuserait une éventuelle collision
résiduelle.

## Extraction DOCX et PDF

### Texte réellement déposé

Pour DOCX et PDF, la source est déposée. Un texte `text/<nom>.txt` ne l'est que s'il reste non vide
après normalisation. Les contrôles, dont NUL, sont remplacés par des espaces, à l'exception de `\n`,
`\r` et `\t`. Le tableau `text` ne contient que les textes effectivement déposés ; `parts` porte
`textExtracted=false` et omet `textName` lorsqu'il n'y a pas de texte. Cela évite de présenter à
l'hôte un texte vide ou contenant NUL.

### DOCX

Seul `word/document.xml` est lu. Les textes des éléments `w:t` sont concaténés, avec un saut de ligne
par paragraphe. Les `DOCTYPE` sont refusés (`DOCX_XXE`). Les entités externes, images, en-têtes,
pieds de page, notes et champs ne sont pas extraits.

### PDF et repli

L'extraction est volontairement limitée aux opérateurs littéraux `Tj`, `TJ`, `'` et `"`. Les chaînes
UTF-16BE/LE avec BOM sont décodées. L'extraction ne reconstruit pas les encodages `Differences` ou
`ToUnicode` : sur un PDF réel qui les utilise, du texte peut être absent ou faux. Les flux sont
précontrôlés avec une limite de décompression, y compris avant le parcours des pages.

Le `/Count` de l'arbre des pages est contrôlé avant `get_pages()` ; s'il est absent ou mensonger, le
nombre effectif de pages est recontrôlé après `get_pages()`. La limite reste 200 pages. Le corpus
`pdf-pages.zip` déclare 201 pages.

Cette restriction évite la table de glyphes de `lopdf`, dont la fonction `Glyph::from_name` produisait
un corps wasm de 527 378 octets et un `FUNCTION_TOO_LARGE` au chargement AOT. Le module allégé est
accepté par Chicory. En exploitation, un PDF sans texte exploitable doit être envoyé au service de
repli docling prévu par l'architecture ; ce repli n'est pas implémenté dans cette flavor.

L'indicateur `quality.readable` est un ratio de caractères, pas une preuve de fidélité : il ne détecte
pas une troncature ni un mauvais encodage.

## Mémoire

Le pic mémoire invité n'est pas exposé par le runtime et n'est pas mesuré par les tests. Les 2 048 pages
(128 Mio) sont un plafond, pas une allocation systématique. L'ordre de grandeur « environ 3× l'entrée »
de la spec 51 est un objectif d'architecture non mesuré pour ce module, pas un résultat acquis.

## Interface

`app.yaml` déclare l'identifiant `demonstration-zip` et le type `ZIP_DEMO`. L'écran affiche la
référence, le type de lot, le statut et le résultat JSON. Le dépôt ne fixe pas le contrat du renderer
(`docs/decisions/169` indique qu'il reste à fixer) : cet écran est une proposition à faire valider par
le validateur et le renderer de l'instance. Aucun renderer n'est livré ici.

## Limites de preuve

- Les corpus sont synthétiques : aucun PDF, DOCX ou JPEG réel de production n'a été validé.
- Les tests prouvent l'exécution directe du wasm par Chicory, la déclaration de démarrage via le
  parseur réel, l'import du bundle et le traitement de bout en bout des trois circuits sur base
  PostgreSQL embarquée et stockage réel.
- La reprise des dépôts appartient au volet hôte de #330. L'IT `DemonstrationZipFlowIT` joue
  l'enchaînement BPMN réel + vrai wasm + `DOCS` + statuts + reprise en base pour `STANDARD`, `SENSIBLE`
  et refus `ZIP_SLIP`. Le circuit `SENSIBLE` vérifie aussi que la clôture conserve `A_VERIFIER` ; ce
  correctif de clôture est couvert unitairement par `CompleteWorkflowLinkUseCaseImplTest`.
- La suppression du ZIP stocké est un choix de démonstration ; elle n'a lieu que sur le chemin de
  succès. En cas de refus, la référence reste disponible pour l'analyse.