package be.myrmacta.infrastructure.signature.eid;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

/**
 * Règle « MOYEN E » du vérificateur : la page sous une signature visible doit être vierge. Partagée entre
 * {@link FinalGraphWalk} (qui refuse) et {@link DssCardSignatureAssembler} (qui renonce à l'apparence plutôt que de
 * faire refuser la signature après le PIN).
 *
 * <p>Le rendu est à l'échelle 1 (un pixel par point). Une page dont l'image tiendrait dans {@link #MAX_PIXELS} est
 * rendue entière, comme avant. Au-delà, seule la zone demandée est rendue : une MediaBox de 14 400 pt ne devient
 * pas une image de toute la page. Si la zone elle-même dépasse le plafond, refus sans allocation
 * (TODO §164, D-EID-ZONE-BUDGET).
 */
final class BlankZone {

    /**
     * 9 millions de pixels : environ 36 Mo en RVB, au-dessus d'une page A0 (2 384 × 3 370) et très en deçà d'une
     * MediaBox maximale (14 400 × 14 400, plus de 200 millions de pixels).
     */
    static final long MAX_PIXELS = 9_000_000L;

    private BlankZone() {}

    /** La zone à rendre dépasse {@link #MAX_PIXELS} : refus, sans allouer l'image. */
    static final class TooLarge extends IOException {
        TooLarge() {
            super("signature zone exceeds the pixel budget");
        }
    }

    /**
     * Vrai si le rectangle PDF {@code {gauche, bas, droite, haut}} est vierge sur la page (à partir de 0) du document :
     * couleur du coin haut gauche comme référence, écart de canal supérieur à 24 compté pour différent, tolérance de
     * 0,2 % des pixels (bord anticrénelé d'un trait voisin). Le rectangle est ramené à la CropBox.
     *
     * @throws TooLarge si la zone, une fois ramenée à la page, dépasse {@link #MAX_PIXELS}
     */
    static boolean isBlank(PDDocument document, int pageIndex, double[] rect) throws IOException {
        PDRectangle crop = document.getPage(pageIndex).getCropBox();
        int widthPx = Math.max((int) Math.floor(crop.getWidth()), 1);
        int heightPx = Math.max((int) Math.floor(crop.getHeight()), 1);
        int x0 = clamp((int) Math.floor(rect[0] - crop.getLowerLeftX()), widthPx);
        int x1 = clamp((int) Math.ceil(rect[2] - crop.getLowerLeftX()), widthPx);
        int y0 = clamp((int) Math.floor(crop.getUpperRightY() - rect[3]), heightPx);
        int y1 = clamp((int) Math.ceil(crop.getUpperRightY() - rect[1]), heightPx);
        if (x1 <= x0 || y1 <= y0) {
            return true;
        }
        int zoneWidth = x1 - x0;
        int zoneHeight = y1 - y0;
        if ((long) zoneWidth * zoneHeight > MAX_PIXELS) {
            throw new TooLarge();
        }
        BufferedImage image;
        int originX;
        int originY;
        if ((long) widthPx * heightPx <= MAX_PIXELS) {
            image = new PDFRenderer(document).renderImage(pageIndex, 1f, ImageType.RGB);
            originX = x0;
            originY = y0;
        } else {
            image = renderZone(document, pageIndex, x0, y0, zoneWidth, zoneHeight);
            originX = 0;
            originY = 0;
        }
        return uniform(image, originX, originY, originX + zoneWidth, originY + zoneHeight);
    }

    /**
     * Rendu de la seule fenêtre {@code [x, x+width) × [y, y+height)} de la page à l'échelle 1. Le décalage est
     * appliqué avant {@link PDFRenderer#renderPageToGraphics}, qui place l'origine en haut à gauche de la CropBox.
     */
    private static BufferedImage renderZone(PDDocument document, int pageIndex, int x, int y, int width, int height)
            throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setBackground(Color.WHITE);
            graphics.translate(-x, -y);
            new PDFRenderer(document).renderPageToGraphics(pageIndex, graphics, 1f);
        } finally {
            graphics.dispose();
        }
        return image;
    }

    private static boolean uniform(BufferedImage image, int x0, int y0, int x1, int y1) {
        int reference = image.getRGB(x0, y0);
        long total = (long) (x1 - x0) * (y1 - y0);
        long differing = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                if (distance(reference, image.getRGB(x, y)) > 24) {
                    differing++;
                }
            }
        }
        return differing * 1000 <= total * 2;
    }

    private static int distance(int a, int b) {
        int dr = Math.abs(((a >> 16) & 0xff) - ((b >> 16) & 0xff));
        int dg = Math.abs(((a >> 8) & 0xff) - ((b >> 8) & 0xff));
        int db = Math.abs((a & 0xff) - (b & 0xff));
        return Math.max(dr, Math.max(dg, db));
    }

    private static int clamp(int value, int max) {
        return Math.max(0, Math.min(value, max));
    }
}
