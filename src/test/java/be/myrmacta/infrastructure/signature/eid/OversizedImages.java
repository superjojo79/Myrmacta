package be.myrmacta.infrastructure.signature.eid;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.graphics.form.PDTransparencyGroup;
import org.apache.pdfbox.pdmodel.graphics.form.PDTransparencyGroupAttributes;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.pattern.PDTilingPattern;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationRubberStamp;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;

/** PDF de test dont une image annonce plus de 9 millions de pixels, sans allouer ce raster. */
final class OversizedImages {

    static final int HUGE = 3_001;

    private OversizedImages() {}

    /** JPEG gris dont l'en-tête SOF annonce {@code width} × {@code height}. Le flux reste court. */
    static byte[] grayJpegHeader(int width, int height) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xFF);
        out.write(0xD8);
        out.write(0xFF);
        out.write(0xC0);
        out.write(0);
        out.write(11);
        out.write(8);
        out.write((height >> 8) & 0xFF);
        out.write(height & 0xFF);
        out.write((width >> 8) & 0xFF);
        out.write(width & 0xFF);
        out.write(1);
        out.write(1);
        out.write(0x11);
        out.write(0);
        out.write(0xFF);
        out.write(0xD9);
        return out.toByteArray();
    }

    /**
     * JPEG gris réellement décodable : tables d'un JPEG ImageIO, dimensions annoncées, un bloc constant répété.
     * 20 000 × 20 000 tient en 4,7 Mio. Aucun bitmap n'est alloué ici.
     */
    static byte[] grayJpeg(int width, int height) throws IOException {
        BufferedImage sample = new BufferedImage(8, 8, BufferedImage.TYPE_BYTE_GRAY);
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        if (!ImageIO.write(sample, "jpg", encoded)) {
            throw new IOException("no JPEG writer");
        }
        byte[] source = encoded.toByteArray();
        int sof = marker(source, 0xC0);
        source[sof + 5] = (byte) (height >> 8);
        source[sof + 6] = (byte) height;
        source[sof + 7] = (byte) (width >> 8);
        source[sof + 8] = (byte) width;
        int sos = marker(source, 0xDA);
        int entropy = sos + 2 + (((source[sos + 2] & 0xFF) << 8) | (source[sos + 3] & 0xFF));
        int blocks = ((width + 7) / 8) * ((height + 7) / 8);
        ByteArrayOutputStream out = new ByteArrayOutputStream(entropy + blocks);
        out.write(source, 0, entropy);
        byte[] unit = {(byte) 0x28, (byte) 0xA2, (byte) 0x8A};
        int written = 0;
        int target = blocks * 6 / 8;
        while (written + unit.length <= target) {
            out.write(unit);
            written += unit.length;
        }
        out.write(0xFF);
        out.write(0xD9);
        return out.toByteArray();
    }

    private static int marker(byte[] data, int type) {
        for (int i = 0; i + 1 < data.length; i++) {
            if ((data[i] & 0xFF) == 0xFF && (data[i + 1] & 0xFF) == type) {
                return i;
            }
        }
        throw new IllegalStateException("JPEG marker " + type + " missing");
    }

    static byte[] a4WithGrayJpeg20000() throws IOException {
        return a4Drawing(image(20_000, 20_000, grayJpeg(20_000, 20_000)));
    }

    static byte[] a4WithJpeg(int dictionaryWidth, int dictionaryHeight, int frameWidth, int frameHeight) throws IOException {
        return a4Drawing(image(dictionaryWidth, dictionaryHeight, grayJpegHeader(frameWidth, frameHeight)));
    }

    static byte[] a4WithHugeMask() throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDResources resources = new PDResources();
            PDImageXObject xobject = image(8, 8, grayJpegHeader(8, 8)).xobject(document, resources);
            COSStream mask = document.getDocument().createCOSStream();
            mask.setInt(COSName.WIDTH, HUGE);
            mask.setInt(COSName.HEIGHT, HUGE);
            mask.setInt(COSName.BITS_PER_COMPONENT, 1);
            mask.setBoolean(COSName.IMAGE_MASK, true);
            try (OutputStream raw = mask.createRawOutputStream()) {
                raw.write(0);
            }
            xobject.getCOSObject().setItem(COSName.MASK, mask);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.drawImage(xobject, 40, 40, 80, 80);
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    /** Image inline : dictionnaire 8 × 8, en-tête JPEG au-delà du plafond. Le décodage allouerait ce raster. */
    static byte[] a4WithHugeInlineImage() throws IOException {
        byte[] jpeg = grayJpegHeader(HUGE, HUGE);
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.appendRawCommands("q\nBI\n/W 8 /H 8 /CS /G /BPC 8 /F /DCTDecode\nID ");
                content.appendRawCommands(jpeg);
                content.appendRawCommands("\nEI\nQ\n");
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    /** Motif de pavage dont la ressource image n'est pas un XObject de la page. */
    static byte[] a4WithHugeImageInPattern() throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDTilingPattern pattern = new PDTilingPattern();
            pattern.setPaintType(PDTilingPattern.PAINT_COLORED);
            pattern.setTilingType(PDTilingPattern.TILING_CONSTANT_SPACING);
            pattern.setBBox(new PDRectangle(80, 80));
            pattern.setXStep(80);
            pattern.setYStep(80);
            PDResources patternResources = new PDResources();
            pattern.setResources(patternResources);
            COSName imageName = patternResources.add(jpeg(document, 8, 8, HUGE, HUGE));
            try (OutputStream raw = pattern.getContentStream().createOutputStream()) {
                raw.write(("q 80 0 0 80 0 0 cm /" + imageName.getName() + " Do Q\n").getBytes(StandardCharsets.US_ASCII));
            }
            PDResources pageResources = new PDResources();
            page.setResources(pageResources);
            COSName patternName = pageResources.add(pattern);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.appendRawCommands("/Pattern cs /" + patternName.getName() + " scn\n40 40 80 80 re f\n");
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    /** Apparence d'annotation : l'image n'est pas dans les XObject de la page. */
    static byte[] a4WithHugeImageInAnnotation() throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDAppearanceStream appearance = new PDAppearanceStream(document);
            appearance.setBBox(new PDRectangle(80, 80));
            appearance.setResources(new PDResources());
            PDImageXObject image = jpeg(document, 8, 8, HUGE, HUGE);
            appearance.getResources().add(image);
            try (PDPageContentStream content = new PDPageContentStream(document, appearance)) {
                content.drawImage(image, 0, 0, 80, 80);
            }
            PDAnnotationRubberStamp stamp = new PDAnnotationRubberStamp();
            stamp.setRectangle(new PDRectangle(40, 40, 80, 80));
            stamp.setPrinted(true);
            PDAppearanceDictionary appearances = new PDAppearanceDictionary();
            appearances.setNormalAppearance(appearance);
            stamp.setAppearance(appearances);
            page.getAnnotations().add(stamp);
            document.save(out);
            return out.toByteArray();
        }
    }

    /** Masque doux d'un état graphique : l'image est dans le groupe, pas dans les XObject de la page. */
    static byte[] a4WithHugeImageInSoftMask() throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDTransparencyGroup group = new PDTransparencyGroup(document);
            group.setBBox(new PDRectangle(80, 80));
            group.setResources(new PDResources());
            COSDictionary transparency = new COSDictionary();
            transparency.setItem(COSName.S, COSName.getPDFName("Transparency"));
            group.setGroup(new PDTransparencyGroupAttributes(transparency));
            PDImageXObject image = jpeg(document, 8, 8, HUGE, HUGE);
            group.getResources().add(image);
            try (org.apache.pdfbox.pdmodel.PDFormContentStream content = new org.apache.pdfbox.pdmodel.PDFormContentStream(group)) {
                content.drawImage(image, 0, 0, 80, 80);
            }
            PDExtendedGraphicsState state = new PDExtendedGraphicsState();
            COSDictionary mask = new COSDictionary();
            mask.setItem(COSName.S, COSName.getPDFName("Luminosity"));
            mask.setItem(COSName.G, group);
            state.getCOSObject().setItem(COSName.SMASK, mask);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.setGraphicsStateParameters(state);
                content.setNonStrokingColor(0f);
                content.addRect(40, 40, 80, 80);
                content.fill();
            }
            document.save(out, org.apache.pdfbox.pdfwriter.compress.CompressParameters.NO_COMPRESSION);
            return out.toByteArray();
        }
    }

    private static byte[] a4Drawing(ImageSpec image) throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDResources resources = new PDResources();
            PDImageXObject xobject = image.xobject(document, resources);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.drawImage(xobject, 40, 40, 80, 80);
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    private static PDImageXObject jpeg(PDDocument document, int width, int height, int frameWidth, int frameHeight)
            throws IOException {
        return image(width, height, grayJpegHeader(frameWidth, frameHeight)).xobject(document, new PDResources());
    }

    private static ImageSpec image(int width, int height, byte[] jpeg) {
        return (document, resources) -> {
            COSStream stream = document.getDocument().createCOSStream();
            stream.setItem(COSName.TYPE, COSName.XOBJECT);
            stream.setItem(COSName.SUBTYPE, COSName.IMAGE);
            stream.setInt(COSName.WIDTH, width);
            stream.setInt(COSName.HEIGHT, height);
            stream.setInt(COSName.BITS_PER_COMPONENT, 8);
            stream.setItem(COSName.COLORSPACE, COSName.DEVICEGRAY);
            stream.setItem(COSName.FILTER, COSName.DCT_DECODE);
            try (OutputStream raw = stream.createRawOutputStream()) {
                raw.write(jpeg);
            }
            return new PDImageXObject(new PDStream(stream), resources);
        };
    }

    @FunctionalInterface
    private interface ImageSpec {
        PDImageXObject xobject(PDDocument document, PDResources resources) throws IOException;
    }
}
