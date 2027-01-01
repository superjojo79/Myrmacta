# Recette — démonstration ZIP

Durée indicative : 10 minutes, hors installation de l'overlay et publication des brouillons.

## 1. Préparer

- Instance intégrant le volet hôte #330 : reprise des pièces d'overlay et variables de démarrage.
- Overlay `zip-reader` 1.x installé, signé et visible dans l'administration.
- Flavor `demonstration-zip` importée, DMN publiée, processus `demonstrationZip` publié.
- Interface `demonstration-zip` importée si un validateur est configuré.
- Les deux fichiers de cette recette : `lot-standard.base64.txt` (1 880 caractères, ZIP de 1 408
  octets) et `lot-piege.base64.txt` (288 caractères, ZIP de 215 octets).

La variable `zipBase64` est limitée à 4 000 caractères par l'hôte. Les deux lots tiennent donc dans le
parcours BPMN ; les plafonds 12 Mio/8 Mio du module ne sont atteignables que par appel direct.

## 2. Lot standard

1. Créer un dossier `ZIP_DEMO`, référence `ZIP-DEMO-001`, type de lot `STANDARD`.
2. Le passer de `DRAFT` à `OUVERT`.
3. Choisir « Démarrer un workflow », puis `demonstrationZip`.
4. Dans le formulaire de démarrage, renseigner le champ requis « Contenu base64 du ZIP » avec le
   contenu exact de `lot-standard.base64.txt` : une chaîne base64, sans guillemets ni retour à la
   ligne ajouté. Démarrer.
5. Vérifier que le dossier passe `EN_COURS`, puis ouvrir et compléter la tâche « Fournir le ZIP en
   base64 » sans ajouter de variable : la base64 a déjà été fournie au démarrage.
6. Laisser les jobs asynchrones s'exécuter.

Résultat attendu :

- `extraction` est un objet JSON avec `"ok":true`, cinq entrées dans `parts` et deux dans `text` ;
- `extractionOk` vaut `true` ;
- les sept dépôts sont repris par l'hôte dans le dossier comme `ATTACHMENT` non classés : métadonnées,
  deux images, DOCX, PDF et deux textes ;
- la DMN rend `circuit=STANDARD` et le statut métier devient `EXTRAIT` ;
- l'archive temporaire est supprimée après extraction.

Le lot standard contient `metadata.json`, deux images, un DOCX et un PDF synthétiques. Les textes
attendus sont `Bonjour ZIP` et `Facture 2026`.

## 3. Lot sensible

Rejouer avec la référence `ZIP-DEMO-002`, le type `SENSIBLE` et le même contenu base64. Le statut
attendu est `A_VERIFIER`, car la DMN rend `REVUE` pour tout type autre que `STANDARD`.

## 4. Refus et absence de dépôt

Rejouer avec la référence `ZIP-DEMO-003`, le type `STANDARD` et le contenu de
`lot-piege.base64.txt`. Cette archive contient un chemin `../`.

Résultat attendu :

- `extractionOk` vaut `false` et `extraction` porte `"code":"ZIP_SLIP"` ;
- aucune pièce n'est déposée ni reprise ;
- le statut devient `REFUS_EXTRACTION` ;
- l'archive temporaire n'est pas supprimée, pour permettre l'analyse.

## 5. Vérifications techniques

- Dans l'administration des overlays, vérifier la version et les plafonds du manifeste.
- Dans l'historique du processus, vérifier que les appels connecteur et overlay sont des jobs
  asynchrones rejouables.
- Dans les journaux, vérifier qu'aucun contenu base64 ni message de l'overlay n'est journalisé.
- Classer manuellement une pièce reprise si besoin : elle arrive sans type de pièce.

Le test d'import de la flavor ne rejoue pas ce parcours métier : il valide le bundle sur l'application
et la déclaration `zipBase64` avec le parseur réel. Les appels directs du module et l'absence de dépôt
sur refus sont couverts par `ZipReaderOverlayTest`.

L'IT `DemonstrationZipFlowIT` rejoue le parcours sur l'application réelle : import de la flavor,
activation de `DOCS`, publication DMN/BPMN, vrai Flowable, vrai wasm `zip-reader`, jobs et reprise en
base. Elle couvre les trois circuits `STANDARD`, `SENSIBLE` et refus `ZIP_SLIP`, avec la vraie base
PostgreSQL embarquée et le vrai stockage.