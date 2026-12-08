package be.myrmacta.infrastructure.signature.eid;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

/**
 * Règle « MOYEN E » du vérificateur : la page sous une signature visible doit être vierge. Partagée entre
 * {@link FinalGraphWalk} (qui refuse) et {@link DssCardSignatureAssembler} (qui renonce à l'apparence plutôt que de
 * faire refuser la signature après le PIN).
 *
 * <p>Le rendu est à l'échelle 1 (un pixel par point), toujours par {@link PDFRenderer#renderImage} : le dessin vers
 * un {@code Graphics2D} rend mal les groupes de transparence. Une page dont l'image tiendrait dans {@link #MAX_PIXELS}
 * est rendue entière. Au-delà, la CropBox est réduite le temps du rendu à la seule zone demandée, puis rétablie. Une
 * zone, une page ou une image XObject au-delà du plafond est refusée sans allouer ce raster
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
    /**
     * Pixels du rendu à l'échelle 1 de la CropBox (ou de la MediaBox si elle est absente) : {@code floor} de chaque
     * côté, comme {@link PDFRenderer#renderImage}. Une rotation de 90° ou 270° échange les côtés, pas le produit.
     */
    static long rasterPixels(PDPage page) {
        PDRectangle crop = page.getCropBox();
        long widthPx = Math.max((long) Math.floor(crop.getWidth()), 1);
        long heightPx = Math.max((long) Math.floor(crop.getHeight()), 1);
        return widthPx * heightPx;
    }

    static boolean isBlank(PDDocument document, int pageIndex, double[] rect) throws IOException {
        PDPage page = document.getPage(pageIndex);
        refuseOversizedImages(page.getResources(), new HashSet<>(), 0);
        PDRectangle crop = page.getCropBox();
        int widthPx = (int) Math.min(Math.max((long) Math.floor(crop.getWidth()), 1), Integer.MAX_VALUE);
        int heightPx = (int) Math.min(Math.max((long) Math.floor(crop.getHeight()), 1), Integer.MAX_VALUE);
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
        if (rasterPixels(page) <= MAX_PIXELS) {
            image = new PDFRenderer(document).renderImage(pageIndex, 1f, ImageType.RGB);
            originX = x0;
            originY = y0;
        } else {
            image = renderZone(document, page, pageIndex, x0, y0, zoneWidth, zoneHeight);
            originX = 0;
            originY = 0;
            zoneWidth = Math.min(zoneWidth, image.getWidth());
            zoneHeight = Math.min(zoneHeight, image.getHeight());
        }
        return uniform(image, originX, originY, originX + zoneWidth, originY + zoneHeight);
    }

    /**
     * Rendu de la fenêtre par {@link PDFRenderer#renderImage}, la CropBox étant réduite à cette fenêtre le temps du
     * dessin puis rétablie. Le dessin vers un {@code Graphics2D} laisse les groupes de transparence vides.
     */
    private static BufferedImage renderZone(PDDocument document, PDPage page, int pageIndex, int x, int y, int width,
            int height) throws IOException {
        PDRectangle original = page.getCropBox();
        float left = original.getLowerLeftX() + x;
        float bottom = original.getUpperRightY() - (y + height);
        page.setCropBox(new PDRectangle(left, bottom, width, height));
        try {
            return new PDFRenderer(document).renderImage(pageIndex, 1f, ImageType.RGB);
        } finally {
            page.setCropBox(original);
        }
    }

    /** Une image XObject (ou son masque) au-delà du plafond est refusée avant {@code getImage}. */
    private static void refuseOversizedImages(PDResources resources, Set<COSBase> seen, int depth) throws IOException {
        if (resources == null) {
            return;
        }
        if (depth > 8) {
            throw new TooLarge();
        }
        for (COSName name : resources.getXObjectNames()) {
            PDXObject object = resources.getXObject(name);
            if (object instanceof PDImageXObject image) {
                if (imagePixels(image) > MAX_PIXELS) {
                    throw new TooLarge();
                }
                PDImageXObject mask = image.getSoftMask();
                if (mask != null && imagePixels(mask) > MAX_PIXELS) {
                    throw new TooLarge();
                }
            } else if (object instanceof PDFormXObject form && seen.add(form.getCOSObject())) {
                refuseOversizedImages(form.getResources(), seen, depth + 1);
            }
        }
    }

    private static long imagePixels(PDImageXObject image) {
        return (long) image.getWidth() * image.getHeight();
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
