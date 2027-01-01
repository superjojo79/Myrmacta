# Démonstration ZIP

Flavor d'exemple au format de bundle 5. Elle montre le chemin d'un lot ZIP : dépôt par le connecteur
`document-storage`, relecture pour le même dossier, extraction par l'overlay signé `zip-reader`, reprise
hôte des dépôts, routage DMN, statut métier et interface applicative. L'issue #330 livre à la fois cette
reprise hôte et ce volet ZIP/démo.

## Prérequis

- une instance Myrmacta avec le volet hôte de #330 : variables déclarées au démarrage et reprise des
  pièces d'overlay ;
- les overlays activés et un paquet `zip-reader` 1.x signé par une clé de confiance ; le gabarit non
  signé est dans `src/test/resources/overlay/zip-reader/` ;
- le connecteur `DOCS` de type `document-storage`, créé par le bundle ;
- pour importer l'interface `UI_APP`, un validateur d'interface configuré ; pour la voir, le renderer de
  l'exploitation. Sans validateur, l'import bloque l'interface et n'écrit rien pour elle.

Les plafonds du manifeste doivent être au moins ceux du gabarit : 2 048 pages de mémoire (128 Mio),
5 000 ms, 12 Mio d'entrée, 512 dépôts, 40 Mio de dépôts et 64 Kio de résultat. Ce sont des plafonds
d'invocation directe du module, pas la capacité du parcours BPMN de démonstration décrit ci-dessous.

## Transport de la démo

Le processus déclare `zipBase64` sur son démarrage :

```xml
<flowable:startVariable name="zipBase64" label="Contenu base64 du ZIP" required="true"/>
```

La valeur est saisie au démarrage manuel du workflow. Les variables de démarrage sont limitées par
l'hôte à 4 000 caractères : le ZIP de cette démo fait donc au plus 3 000 octets décodés, moins avec le
padding base64. Le connecteur `DOCS` accepte 5 Mio par défaut, mais cette limite plus large n'élargit
pas celle de la variable. Les plafonds 12 Mio d'enveloppe et 8 Mio de ZIP décodé du module ne sont
atteignables que par invocation directe runtime/ABI, pas par ce BPMN.

Les deux lots fournis restent très en dessous de cette borne : `lot-standard.base64.txt` fait
1 880 caractères, soit 1 408 octets de ZIP, et `lot-piege.base64.txt` 288 caractères, soit 215 octets.

## Contenu

| Élément | Rôle |
|---|---|
| `bundle/dossier-types/ZIP_DEMO.json` | référence et type de lot (`STANDARD` ou `SENSIBLE`) |
| `bundle/connectors/DOCS.json` | stockage/relecture/suppression du ZIP dans le dossier |
| `bundle/bpmn/demonstrationZip.bpmn20.xml` | variable de démarrage, dépôt, extraction, reprise, nettoyage et routage |
| `bundle/dmn/routageZip.dmn` | `STANDARD` → extraction terminée, autre valeur → revue |
| `bundle/workflow-configs/demonstrationZip.json` | statuts `EXTRAIT`, `A_VERIFIER`, `REFUS_EXTRACTION` |
| `bundle/ui/demonstration-zip/` | manifeste d'interface et écran de consultation |

La recette jouable est [demo/recipe.md](demo/recipe.md). Le contrat fonctionnel et les limites sont dans
[SPEC.md](SPEC.md). La correspondance avec les preuves est dans [TRACABILITE.md](TRACABILITE.md).

## Import

1. Installer et vérifier l'overlay, puis importer cette flavor depuis l'administration.
2. Publier la DMN `routageZip`, relancer l'import, puis relire et publier le processus `demonstrationZip`.
3. Vérifier que l'interface `demonstration-zip` n'est pas restée `BLOCKED`.
4. Créer un dossier `ZIP_DEMO`, le passer de `DRAFT` à `OUVERT`, démarrer `demonstrationZip` en collant
   la base64, puis suivre la recette.

L'archive ZIP est supprimée par le processus seulement après une extraction acceptée. Sur un refus, elle
est conservée pour l'analyse et aucune pièce n'est reprise par l'hôte.

Après un résultat `"ok":true`, les dépôts de l'overlay sont repris dans le dossier désigné par la variable
plateforme `dossierId` comme éléments `ATTACHMENT` non classés, avec leur nom de dépôt comme libellé.
La reprise est tout ou rien et ne crée pas de doublon si le job est rejoué ; un utilisateur peut ensuite
classer les pièces. Un résultat `"ok":false` ne laisse aucune pièce.

## Couverture et limites de preuve

Le module est testé en direct par Chicory, l'import du bundle sur l'application et l'IT
`DemonstrationZipFlowIT` couvre le BPMN réel, le vrai wasm versionné, `DOCS`, les statuts et la reprise
en base pour les circuits `STANDARD`, `SENSIBLE` et refus `ZIP_SLIP`. Elle utilise la base PostgreSQL
embarquée et le vrai stockage. L'écran reste une proposition déclarative : le contrat entre le renderer
et les fichiers de `screens/` n'est pas fixé dans ce dépôt.