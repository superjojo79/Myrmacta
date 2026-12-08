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

- **D-EID-ZONE-BUDGET.** Le rendu reste à l'échelle 1 (un pixel par point). Jusqu'à 9 millions de pixels (au-dessus
  d'une page A0, environ 36 Mo en RVB), la page est rendue entière, comme avant : les décisions de zone vide des
  documents usuels ne changent pas. Au-delà, seule la zone demandée est rendue, par décalage du contexte graphique
  avant le dessin PDFBox. Si la zone elle-même dépasse 9 millions de pixels, refus sans allouer l'image. À la
  préparation et à l'assemblage, ce refus est le repli « trop grande » : signature invisible, motif journalisé avec
  le rang, sans donnée personnelle. Au vérificateur, le téléversement est refusé (`CONTENT_MODIFIED`). Écarté :
  refuser toute page dont le rendu entier dépasserait le plafond, ce qui aurait rendu invisible une signature dont
  le cadre de 85 × 37 pt est vierge sur une grande page.
- **Une lecture.** Le repère et le contrôle du cadre (hors page, chevauchement, zone vide) partagent le document déjà
  ouvert. L'assemblage DSS du PDF signé reste une lecture séparée.
- **D-EID-ANCHOR-TIMEOUT.** Le délai de 20 s dépassé lève `SignatureAnchorReadTimeoutException`, à la préparation
  comme à l'assemblage. Les deux API répondent 422, `code` = `SIGNATURE_ANCHOR_READ_TIMEOUT`, sans le message
  technique. Le signataire recommence. Pas de repli invisible : il changerait les octets signés (§156).

**Hors lot.** La comparaison visuelle de DSS (captures de page) rend encore la page entière. Elle est postérieure au
contrôle de zone vide : une zone au-delà du plafond est refusée avant. Une page géante dont la zone de signature
tient dans le plafond atteint encore cette comparaison.

**Impacte.** `docs/specs/30-signature-electronique.md`, `docs/decisions/identifiants.md`,
`docs/decisions/156-signature-eid-visible-par-ancre.md`.
