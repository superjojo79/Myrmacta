# §164 — Bornes du rendu et de la lecture pour la signature eID visible

> **Statut :** clos · point de premier niveau · [registre](README.md)

Clos le 2026-12-08 (issue [#148](https://github.com/superjojo79/Myrmacta/issues/148)). Prolonge
[§156](156-signature-eid-visible-par-ancre.md) (D-EID-VISIBLE).

**Constat.** `BlankZone.isBlank` rendait la page entière à l'échelle 1, sans plafond. Une MediaBox de 14 400 pt
(maximum du format) produit plus de 200 millions de pixels. La même méthode sert la préparation, l'assemblage et le
vérificateur. `SignatureAnchors.find` puis le contrôle du cadre ouvraient chacun le PDF. Un délai de lecture dépassé
levait `IllegalStateException` : 500 générique sur le portail, 409 recopiant le message technique sur l'API
instructeur.

**Décisions.**

- **D-EID-ZONE-BUDGET.** Le rendu reste à l'échelle 1 (un pixel par point), toujours par `PDFRenderer.renderImage`.
  Jusqu'à 9 millions de pixels (au-dessus d'une page A0, environ 36 Mo en RVB ; une page carrée d'environ 3 100 pt
  dépasse le plafond), la page est rendue entière : les décisions de zone vide des documents usuels ne changent pas.
  Au-delà, la CropBox est réduite le temps du rendu à la seule zone, puis rétablie. Le dessin vers un `Graphics2D`
  (`renderPageToGraphics`) est écarté : sur le serveur il peint un groupe de transparence comme un aplat, et la zone
  est alors tenue pour vierge. Si la zone elle-même dépasse 9 millions de pixels, refus sans allouer l'image.
  Chaque image réellement peinte passe par un seul contrôle, avant `getImage` : dimensions du dictionnaire, en-tête
  JPEG lu sur le flux brut si elles sont plus grandes, masque explicite et masque doux. PDFBox décode une image
  inline dans son constructeur, donc ce cas est lu sur les octets bruts de l'opérateur `BI`. Le sous-échantillonnage
  de PDFBox, plafonné à 8, ne sert pas de borne. Ce contrôle voit une image venue d'un XObject, d'un motif, d'une
  apparence d'annotation ou d'un masque, sans les énumérer. À la préparation et à l'assemblage, une page ou une image
  au-delà du plafond lève `SignaturePageTooLargeException` avant le condensé : pas de repli invisible, qui serait
  refusé après le code PIN. Les deux API répondent 422, `code` = `SIGNATURE_PAGE_TOO_LARGE`. Le message dit de
  joindre l'expéditeur ; il ne propose pas de resigner le même fichier.
- **Comparaison visuelle.** Avant les captures de DSS (page entière, deux fois, image décodée à sa taille native),
  le vérificateur rend les mêmes pages avec ce contrôle. Une page ou une image au-delà du plafond refuse le
  téléversement (`CONTENT_MODIFIED`), signature visible ou invisible, sans allouer le raster. La comparaison n'est
  pas sautée : un écart visuel sur une page qu'on ne peut pas rendre ne doit pas passer.
- **Une lecture.** Le repère et le contrôle du cadre (hors page, chevauchement, zone vide) partagent le document déjà
  ouvert. L'assemblage DSS du PDF signé reste une lecture séparée.
- **D-EID-ANCHOR-TIMEOUT.** Le délai de 20 s dépassé lève `SignatureAnchorReadTimeoutException`, à la préparation
  comme à l'assemblage. Les deux API répondent 422, `code` = `SIGNATURE_ANCHOR_READ_TIMEOUT`, sans le message
  technique. Le signataire recommence. Pas de repli invisible : il changerait les octets signés (§156).
- **D-EID-RENDER-TIMEOUT.** Le rendu de la zone vide (`BlankZone.isBlank`, comparaison visuelle comprise) est borné à
  20 s par page, vérifiées à chaque opérateur du flux de contenu. Le délai dépassé lève `BlankZone.TooLarge` : mêmes
  réponses qu'une page trop lourde (422 `SIGNATURE_PAGE_TOO_LARGE`), pas de code distinct. `isBlank` refuse aussi une
  page tournée avant tout rendu (la fenêtre calculée sur la CropBox n'est pas celle que PDFBox dessine) : les appelants
  répondent « illisible », comme avant pour la page tournée.

**Revue du 2026-12-08 (PR #218).** La seconde revue demandait le même plafond pour une image décodée à sa taille
native (y compris une signature invisible) et pour les images que le parcours des XObject ne voit pas, ainsi que le
refus d'une page trop grande avant le code PIN. C'est le contrôle unique ci-dessus, et `SIGNATURE_PAGE_TOO_LARGE`.
L'issue [#222](https://github.com/superjojo79/Myrmacta/issues/222) est périmée : la comparaison visuelle est déjà
bornée ici. Les constats bas [#219](https://github.com/superjojo79/Myrmacta/issues/219) à
[#221](https://github.com/superjojo79/Myrmacta/issues/221) restent ouverts.

**Impacte.** `docs/specs/30-signature-electronique.md`, `docs/decisions/identifiants.md`,
`docs/decisions/156-signature-eid-visible-par-ancre.md`.
