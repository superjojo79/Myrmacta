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
  Jusqu'à 9 millions de pixels (au-dessus d'une page A0, environ 36 Mo en RVB), la page est rendue entière : les
  décisions de zone vide des documents usuels ne changent pas. Au-delà, la CropBox est réduite le temps du rendu à la
  seule zone, puis rétablie. Le dessin vers un `Graphics2D` (`renderPageToGraphics`) est écarté : sur le serveur il
  peint un groupe de transparence comme un aplat, et la zone est alors tenue pour vierge. Si la zone elle-même
  dépasse 9 millions de pixels, refus sans allouer l'image. Une image XObject, ou son masque, dont la largeur ×
  hauteur dépasse ce plafond est refusée avant le décodage (le sous-échantillonnage de PDFBox est plafonné à 8 et ne
  garantit pas la borne). À la préparation et à l'assemblage, ce refus est le repli « trop grande » : signature
  invisible, motif journalisé avec le rang, sans donnée personnelle. Au vérificateur, le téléversement est refusé
  (`CONTENT_MODIFIED`).
- **Comparaison visuelle.** Avant les captures de DSS (page entière, deux fois), toute page dont le raster dépasse
  9 millions de pixels est refusée, signature visible ou invisible. Le calcul est celui de `BlankZone.rasterPixels`
  (CropBox, `floor`, échelle 1). La comparaison n'est pas sautée : un écart visuel sur une page qu'on ne peut pas
  rendre ne doit pas passer.
- **Une lecture.** Le repère et le contrôle du cadre (hors page, chevauchement, zone vide) partagent le document déjà
  ouvert. L'assemblage DSS du PDF signé reste une lecture séparée.
- **D-EID-ANCHOR-TIMEOUT.** Le délai de 20 s dépassé lève `SignatureAnchorReadTimeoutException`, à la préparation
  comme à l'assemblage. Les deux API répondent 422, `code` = `SIGNATURE_ANCHOR_READ_TIMEOUT`, sans le message
  technique. Le signataire recommence. Pas de repli invisible : il changerait les octets signés (§156).

**Revue du 2026-12-08 (PR #218, constats H1, M1, M2).** Les trois points ci-dessus sur la comparaison visuelle, les
images XObject et le rendu par `renderImage` corrigent cette revue. Les constats bas restent les issues
[#219](https://github.com/superjojo79/Myrmacta/issues/219) à
[#222](https://github.com/superjojo79/Myrmacta/issues/222).

**Impacte.** `docs/specs/30-signature-electronique.md`, `docs/decisions/identifiants.md`,
`docs/decisions/156-signature-eid-visible-par-ancre.md`.
