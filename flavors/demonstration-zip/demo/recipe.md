# Recette — démonstration ZIP

Durée indicative : 10 minutes, hors installation de l'overlay et publication des brouillons.

## 1. Préparer

- Overlay `zip-reader` 1.x installé, signé et visible dans l'administration.
- Flavor `demonstration-zip` importée, DMN publiée, processus `demonstrationZip` publié.
- Interface `demonstration-zip` importée si un validateur est configuré.
- Deux fichiers de cette recette : `lot-standard.base64.txt` et `lot-piege.base64.txt`.

## 2. Lot standard

1. Créer un dossier `ZIP_DEMO`, référence `ZIP-DEMO-001`, type de lot `STANDARD`.
2. Ouvrir la tâche « Fournir le ZIP en base64 ».
3. La compléter avec la variable de processus `zipBase64`, dont la valeur est le contenu exact de
   `lot-standard.base64.txt` (une chaîne base64, sans guillemets ni retour à la ligne ajouté).
4. Laisser les jobs asynchrones s'exécuter.

Résultat attendu :

- `extraction` est un objet JSON avec `"ok":true`, cinq entrées dans `parts` et deux dans `text` ;
- `extractionOk` vaut `true` ;
- la DMN rend `circuit=STANDARD` et le statut métier devient `EXTRAIT` ;
- les pièces sources et les deux textes sont repris par le volet hôte de l'issue #330 ;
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
- aucune pièce n'est déposée ;
- le statut devient `REFUS_EXTRACTION` ;
- l'archive temporaire n'est pas supprimée, pour permettre l'analyse.

## 5. Vérifications techniques

- Dans l'administration des overlays, vérifier la version et les plafonds du manifeste.
- Dans l'historique du processus, vérifier que les appels connecteur et overlay sont des jobs
  asynchrones rejouables.
- Dans les journaux, vérifier qu'aucun contenu base64 ni message de l'overlay n'est journalisé.

Le test d'import de la flavor ne rejoue pas ce parcours métier : il valide le bundle sur l'application.
Les appels directs du module et l'absence de dépôt sur refus sont couverts par `ZipReaderOverlayTest`.