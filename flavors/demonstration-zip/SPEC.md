# Spécification — démonstration ZIP

## Objet

Démontrer une extraction de pièces sans service externe et sans code Java ajouté à l'exécution. La
flavor reste de la donnée : BPMN, DMN, type de dossier, connecteur, statuts et interface. Le seul code
exécuté est l'overlay WebAssembly `zip-reader`, installé et signé par l'opérateur.

Le contrat d'installation et d'appel est celui de [la spec 51 des overlays](../../docs/specs/51-overlays.md).
Aucune clé privée ni signature de démonstration n'est versionnée.

## Parcours BPMN

1. La tâche `utDepot` reçoit la variable de processus `zipBase64`, sans la recopier dans un champ de
   dossier. La recette fournit deux lots d'exemple.
2. `stockerZip` appelle `DOCS` (`STORE`) avec cette valeur et `contentType=application/zip`. L'appel est
   fait dans le contexte du dossier : le connecteur enregistre donc la référence pour ce dossier.
3. `memoriserRef` copie `connectorResult.storageRef` dans `zipStorageRef`.
4. `lireZip` appelle `DOCS` (`RETRIEVE`) pour cette référence. Le connecteur refuse toute référence
   qu'il n'a pas lui-même stockée pour ce dossier. Il rend `connectorResult.content` en base64.
5. `extractionZip` appelle l'overlay littéral `zip-reader` avec l'expression `connectorResult.content`.
   Le délégué sérialise la chaîne en JSON ; l'overlay accepte cette enveloppe de chaîne base64.
6. Si `extractionOk` est faux, le processus pose `REFUS_EXTRACTION` et conserve l'archive. Sinon, il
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
base64 ne sont pas acceptés. La taille maximale de l'enveloppe est 12 Mio ; celle du ZIP décodé est
8 Mio.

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
| manifeste d'appel | 2 048 pages (128 Mio), 5 000 ms, 12 Mio d'entrée |

Contrôles de forme : nom UTF-8 sûr, pas de chemin absolu, `..`, `.`, segment vide, séparateur `\`, `:`,
caractère de contrôle ou de format ; pas de lien symbolique ni d'entrée chiffrée ; pas de collision de
noms à la casse ou à la normalisation Unicode près. Les tailles déclarées et réelles sont contrôlées.
Un ratio de compression supérieur à 200 est refusé au-delà de 1 Mio déclaré. Une entrée exactement à
une borne est acceptée.

Types admis : JSON de métadonnées (au moins un requis), PNG, JPEG, DOCX et PDF. Tout autre type rend
`ZIP_UNEXPECTED_TYPE`. Les métadonnées sont déposées telles quelles. Les images sont déposées avec
leur largeur, hauteur, surface et un EXIF limité à quelques champs ; seule la présence de GPS est
signalée, jamais les coordonnées. Pour DOCX et PDF, la source et un texte `text/<nom>.txt` sont
déposés.

Les erreurs métier rendent `{"ok":false,"code":...,"message":...}` et aucun dépôt. Toutes les pièces
sont préparées en mémoire ; `env.put` n'est appelé qu'après validation et sérialisation complètes.
L'hôte reste néanmoins maître du tout-ou-rien et d'un éventuel `DEPOSIT_REFUSED`.

## Extraction DOCX

Seul `word/document.xml` est lu. Les textes des éléments `w:t` sont concaténés, avec un saut de ligne
par paragraphe. Les `DOCTYPE` sont refusés (`DOCX_XXE`). Les entités externes, images, en-têtes,
pieds de page, notes et champs ne sont pas extraits.

## Extraction PDF et repli

L'extraction est volontairement limitée aux opérateurs littéraux `Tj`, `TJ`, `'` et `"`. Elle ne
reconstruit pas les encodages `Differences` ou `ToUnicode` : sur un PDF réel qui les utilise, du texte
peut être absent ou faux. Les flux sont précontrôlés avec une limite de décompression, y compris avant
le parcours des pages.

Cette restriction évite la table de glyphes de `lopdf`, dont la fonction `Glyph::from_name` produisait
un corps wasm de 527 378 octets et un `FUNCTION_TOO_LARGE` au chargement AOT. Le module allégé est
accepté par Chicory. En exploitation, un PDF sans texte exploitable doit être envoyé au service de
repli docling prévu par l'architecture ; ce repli n'est pas implémenté dans cette flavor.

L'indicateur `quality.readable` est un ratio de caractères, pas une preuve de fidélité : il ne détecte
pas une troncature ni un mauvais encodage.

## Interface

`app.yaml` déclare l'identifiant `demonstration-zip` et le type `ZIP_DEMO`. L'écran affiche la
référence, le type de lot, le statut et le résultat JSON. Le dépôt ne fixe pas le contrat du renderer
(`docs/decisions/169` indique qu'il reste à fixer) : cet écran est une proposition à faire valider par
le validateur et le renderer de l'instance. Aucun renderer n'est livré ici.

## Limites de preuve

- Les corpus sont synthétiques : aucun PDF, DOCX ou JPEG réel de production n'a été validé.
- Les tests prouvent l'exécution directe du wasm par Chicory et l'import du bundle, pas le traitement
  complet de dossiers réels.
- La reprise des pièces déposées dans les pièces du dossier appartient au volet hôte de l'issue #330.
- La suppression du ZIP stocké est un choix de démonstration ; elle n'a lieu que sur le chemin de
  succès. En cas de refus, la référence reste disponible pour l'analyse.