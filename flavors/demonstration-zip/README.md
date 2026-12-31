# Démonstration ZIP

Flavor d'exemple au format de bundle 5. Elle montre le chemin complet d'un lot ZIP : dépôt par le
connecteur `document-storage`, relecture par le même connecteur pour le même dossier, extraction par
l'overlay signé `zip-reader`, routage DMN, statut métier et interface applicative.

## Prérequis

- une instance Myrmacta avec les overlays activés et un paquet `zip-reader` 1.x signé par une clé de
  confiance ; le gabarit non signé est dans `src/test/resources/overlay/zip-reader/` ;
- le connecteur `DOCS` de type `document-storage`, créé par le bundle ;
- pour importer l'interface `UI_APP`, un validateur d'interface configuré ; pour la voir, le renderer de
  l'exploitation. Sans validateur, l'import bloque l'interface et n'écrit rien pour elle ;
- les plafonds du manifeste d'overlay doivent être au moins ceux du gabarit : 2 048 pages de mémoire,
  5 000 ms, 12 Mio d'entrée, 512 dépôts, 40 Mio de dépôts et 64 Kio de résultat.

## Contenu

| Élément | Rôle |
|---|---|
| `bundle/dossier-types/ZIP_DEMO.json` | référence et type de lot (`STANDARD` ou `SENSIBLE`) |
| `bundle/connectors/DOCS.json` | stockage/relecture/suppression du ZIP dans le dossier |
| `bundle/bpmn/demonstrationZip.bpmn20.xml` | dépôt, extraction, nettoyage et routage |
| `bundle/dmn/routageZip.dmn` | `STANDARD` → extraction terminée, autre valeur → revue |
| `bundle/workflow-configs/demonstrationZip.json` | statuts `EXTRAIT`, `A_VERIFIER`, `REFUS_EXTRACTION` |
| `bundle/ui/demonstration-zip/` | manifeste d'interface et écran de consultation |

La recette jouable est [demo/recipe.md](demo/recipe.md). Le contrat fonctionnel et les limites sont dans
[SPEC.md](SPEC.md). La correspondance avec les preuves est dans [TRACABILITE.md](TRACABILITE.md).

## Import

1. Installer et vérifier l'overlay, puis importer cette flavor depuis l'administration.
2. Publier la DMN `routageZip`, relancer l'import, puis relire et publier le processus `demonstrationZip`.
3. Vérifier que l'interface `demonstration-zip` n'est pas restée `BLOCKED`.
4. Créer un dossier `ZIP_DEMO` et suivre la recette.

L'archive ZIP est supprimée par le processus seulement après une extraction acceptée. Sur un refus, elle
est conservée pour l'analyse et aucune pièce n'est déposée par l'overlay.

## Ce que cette flavor ne prouve pas

Le module est testé en direct par Chicory et l'import du bundle est testé sur l'application. Le parcours
BPMN de bout en bout demande la reprise des pièces déposées par `OverlayCallDelegate`, livrée par le
volet hôte de l'issue #330. Sur le socle antérieur, cette brique refuse encore tout appel qui rend des
pièces. L'écran est une proposition déclarative : le contrat entre le renderer et les fichiers de
`screens/` n'est pas fixé dans ce dépôt.