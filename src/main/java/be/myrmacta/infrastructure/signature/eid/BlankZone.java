package be.myrmacta.infrastructure.signature.eid;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDInlineImage;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.rendering.ImageType;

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

    /** Durée maximale d'un rendu de page : le même ordre de grandeur que la lecture du repère (20 s). */
    static final Duration RENDER_BUDGET = Duration.ofSeconds(20);

    private BlankZone() {}

    /**
     * Le rendu dépasse son budget : {@link #MAX_PIXELS} (refus sans allouer l'image) ou {@link #RENDER_BUDGET}
     * (rendu interrompu). Les appelants répondent comme pour une page trop lourde.
     */
    static final class TooLarge extends IOException {
        TooLarge() {
            super("signature zone exceeds the pixel budget");
        }

        private TooLarge(String message) {
            super(message);
        }

        static TooLarge timeout() {
            return new TooLarge("signature zone render exceeded its time budget");
        }
    }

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

    /**
     * Vrai si le rectangle PDF {@code {gauche, bas, droite, haut}} est vierge sur la page (à partir de 0) du document :
     * couleur du coin haut gauche comme référence, écart de canal supérieur à 24 compté pour différent, tolérance de
     * 0,2 % des pixels (bord anticrénelé d'un trait voisin). Le rectangle est ramené à la CropBox.
     *
     * @throws TooLarge si la zone, une image peinte ou la page dépasse {@link #MAX_PIXELS}
     */
    static boolean isBlank(PDDocument document, int pageIndex, double[] rect) throws IOException {
        return isBlank(document, pageIndex, rect, RENDER_BUDGET);
    }

    /**
     * Comme {@link #isBlank(PDDocument, int, double[])}, avec un budget de rendu explicite.
     *
     * @throws IOException (hors {@link TooLarge}) si la page est tournée : la fenêtre calculée sur la CropBox ne
     *     serait pas celle que {@code PDFRenderer} dessine, la zone ne peut pas être vérifiée
     */
    static boolean isBlank(PDDocument document, int pageIndex, double[] rect, Duration budget) throws IOException {
        PDPage page = document.getPage(pageIndex);
        if (page.getRotation() % 360 != 0) {
            throw new IOException("a rotated page cannot be checked");
        }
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
            image = new BudgetedPdfRenderer(document, budget).renderImage(pageIndex, 1f, ImageType.RGB);
            originX = x0;
            originY = y0;
        } else {
            image = renderZone(document, page, pageIndex, x0, y0, zoneWidth, zoneHeight, budget);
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
            int height, Duration budget) throws IOException {
        PDRectangle original = page.getCropBox();
        float left = original.getLowerLeftX() + x;
        float bottom = original.getUpperRightY() - (y + height);
        page.setCropBox(new PDRectangle(left, bottom, width, height));
        try {
            return new BudgetedPdfRenderer(document, budget).renderImage(pageIndex, 1f, ImageType.RGB);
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
        return declaredPixels(image.getCOSObject());
    }

    /**
     * Image inline : PDFBox décode le flux dans le constructeur, avant {@code drawImage}. On lit le dictionnaire
     * (noms courts compris) et l'en-tête JPEG sur les octets bruts.
     */
    static void refuseInlineImage(COSDictionary parameters, byte[] data) throws IOException {
        if (Math.max(inlinePixels(parameters), jpegFramePixels(data)) > MAX_PIXELS) {
            throw new TooLarge();
        }
    }

    /**
     * Refuse avant {@code getImage} : dimensions du dictionnaire, en-tête JPEG si le flux est plus grand, masque
     * explicite et masque doux. Les dimensions viennent du dictionnaire, pas de {@code getWidth}, qui décode un JPX.
     */
    static void refuseIfImageTooLarge(PDImage image) throws IOException {
        if (Math.max(declaredPixels(image.getCOSObject()), jpegFramePixels(image)) > MAX_PIXELS) {
            throw new TooLarge();
        }
        refuseMask(image.getCOSObject().getDictionaryObject(COSName.MASK));
        refuseMask(image.getCOSObject().getDictionaryObject(COSName.SMASK));
    }

    /** Rend les pages que la comparaison visuelle rendrait, et refuse une image trop grande avant son décodage. */
    static void renderWithinBudget(PDDocument document, int maxPages) throws IOException {
        int limit = maxPages > 0 ? Math.min(document.getNumberOfPages(), maxPages) : document.getNumberOfPages();
        BudgetedPdfRenderer renderer = new BudgetedPdfRenderer(document);
        for (int i = 0; i < limit; i++) {
            if (rasterPixels(document.getPage(i)) > MAX_PIXELS) {
                throw new TooLarge();
            }
            BufferedImage image = renderer.renderImage(i, 1f, ImageType.RGB);
            image.flush();
        }
    }

    private static void refuseMask(COSBase mask) throws IOException {
        if (mask instanceof COSStream stream && Math.max(declaredPixels(stream), jpegFramePixels(stream)) > MAX_PIXELS) {
            throw new TooLarge();
        }
    }

    private static long inlinePixels(COSDictionary parameters) {
        long standard = declaredPixels(parameters);
        int width = parameters.getInt(COSName.getPDFName("W"), 0);
        int height = parameters.getInt(COSName.getPDFName("H"), 0);
        if (width <= 0 || height <= 0) {
            return standard;
        }
        return Math.max(standard, (long) width * height);
    }

    private static long declaredPixels(COSDictionary dictionary) {
        int width = dictionary.getInt(COSName.WIDTH, 0);
        int height = dictionary.getInt(COSName.HEIGHT, 0);
        if (width <= 0 || height <= 0) {
            return 0;
        }
        return (long) width * height;
    }

    /** Pixels annoncés par l'en-tête JPEG (SOF), 0 si le flux n'est pas un JPEG ou si l'en-tête est absent. */
    private static long jpegFramePixels(PDImage image) throws IOException {
        if (!isDct(image.getCOSObject())) {
            return 0;
        }
        if (image instanceof PDImageXObject xobject) {
            try (InputStream in = xobject.getCOSObject().createRawInputStream()) {
                return jpegFramePixels(prefix(in));
            }
        }
        if (image instanceof PDInlineImage inline) {
            byte[] data = inline.getData();
            int length = Math.min(data.length, JPEG_HEADER_LIMIT);
            byte[] header = new byte[length];
            System.arraycopy(data, 0, header, 0, length);
            return jpegFramePixels(header);
        }
        return 0;
    }

    private static long jpegFramePixels(COSStream stream) throws IOException {
        if (!isDct(stream)) {
            return 0;
        }
        try (InputStream in = stream.createRawInputStream()) {
            return jpegFramePixels(prefix(in));
        }
    }

    private static boolean isDct(COSDictionary dictionary) {
        COSBase filter = dictionary.getDictionaryObject(COSName.FILTER);
        if (COSName.DCT_DECODE.equals(filter)) {
            return true;
        }
        if (filter instanceof COSArray array) {
            for (int i = 0; i < array.size(); i++) {
                if (COSName.DCT_DECODE.equals(array.getObject(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final int JPEG_HEADER_LIMIT = 65_536;

    private static byte[] prefix(InputStream in) throws IOException {
        byte[] buffer = new byte[JPEG_HEADER_LIMIT];
        int read = 0;
        while (read < buffer.length) {
            int n = in.read(buffer, read, buffer.length - read);
            if (n < 0) {
                break;
            }
            read += n;
        }
        if (read == buffer.length) {
            return buffer;
        }
        byte[] exact = new byte[read];
        System.arraycopy(buffer, 0, exact, 0, read);
        return exact;
    }

    /** {@code 0} si aucun marqueur SOF n'est trouvé dans {@code header}. */
    private static long jpegFramePixels(byte[] header) {
        int i = 0;
        while (i + 9 < header.length) {
            if ((header[i] & 0xFF) != 0xFF) {
                i++;
                continue;
            }
            int marker = header[i + 1] & 0xFF;
            if (marker == 0xD8 || marker == 0xD9 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                i += 2;
                continue;
            }
            if (i + 4 > header.length) {
                break;
            }
            int length = ((header[i + 2] & 0xFF) << 8) | (header[i + 3] & 0xFF);
            if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                int height = ((header[i + 5] & 0xFF) << 8) | (header[i + 6] & 0xFF);
                int width = ((header[i + 7] & 0xFF) << 8) | (header[i + 8] & 0xFF);
                return (long) width * height;
            }
            if (length < 2) {
                break;
            }
            i += 2 + length;
        }
        return 0;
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
