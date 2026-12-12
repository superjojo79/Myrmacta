package be.myrmacta.infrastructure.signature.eid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.infrastructure.signature.SignatureAnchors;
import be.myrmacta.infrastructure.signature.SignatureAnchors.AnchorBox;
import be.myrmacta.infrastructure.signature.eid.EidTestPdfs.Anchor;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDFormContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.form.PDTransparencyGroup;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** TODO §164 (D-EID-ZONE-BUDGET) — le rendu d'une zone vide ne charge pas une MediaBox de 14 400 pt. */
class BlankZoneTest {

    private static final float MAX_PAGE = 14_400f;

    @Test
    @DisplayName("MediaBox maximale, zone du cadre entier : refus explicite, sans rendu de la page")
    void aZoneThatExceedsThePixelBudgetIsRefused() throws Exception {
        byte[] pdf = maxPage(EidTestPdfs.basePdf());

        assertThatThrownBy(() -> {
            try (PDDocument document = Loader.loadPDF(pdf)) {
                org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(3), () ->
                        BlankZone.isBlank(document, 0, new double[] {0, 0, MAX_PAGE, MAX_PAGE}));
            }
        }).isInstanceOf(BlankZone.TooLarge.class);
    }

    @Test
    @DisplayName("MediaBox maximale, ancre blanche : la petite zone est vierge")
    void aSmallBlankZoneOnTheMaximumPageIsBlank() throws Exception {
        byte[] pdf = maxPage(EidTestPdfs.basePdfWithAnchors(1, 0, new Anchor(0, 1, 100, 300)));
        AnchorBox anchor = SignatureAnchors.locate(pdf, 1).orElseThrow();

        try (PDDocument document = Loader.loadPDF(pdf)) {
            boolean blank = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(3),
                    () -> BlankZone.isBlank(document, 0, frame(document.getPage(0), anchor)));
            assertThat(blank).isTrue();
        }
    }

    @Test
    @DisplayName("MediaBox maximale, ancre noire : la petite zone n'est pas vierge")
    void aSmallInkZoneOnTheMaximumPageIsNotBlank() throws Exception {
        byte[] pdf = maxPage(EidTestPdfs.basePdfWithAnchors(1, 0, new Anchor(0, 1, 100, 300).black()));
        AnchorBox anchor = SignatureAnchors.locate(pdf, 1).orElseThrow();

        try (PDDocument document = Loader.loadPDF(pdf)) {
            boolean blank = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(3),
                    () -> BlankZone.isBlank(document, 0, frame(document.getPage(0), anchor)));
            assertThat(blank).isFalse();
        }
    }

    /** Même conversion que l'assemblage : coin haut gauche DSS vers rectangle PDF. */
    private static double[] frame(PDPage page, AnchorBox anchor) {
        PDRectangle media = page.getMediaBox();
        double left = media.getLowerLeftX() + anchor.originX();
        double top = media.getUpperRightY() - anchor.originY();
        return new double[] {left, top - anchor.height(), left + anchor.width(), top};
    }

    @Test
    @DisplayName("JPEG plus grand que son dictionnaire : refus avant décodage")
    void aJpegLargerThanItsDictionaryIsRefused() throws Exception {
        assertRefused(OversizedImages.a4WithJpeg(8, 8, OversizedImages.HUGE, OversizedImages.HUGE));
    }

    @Test
    @DisplayName("Masque pochoir au-delà de 9 Mpx : refus avant décodage")
    void aStencilMaskLargerThanTheBudgetIsRefused() throws Exception {
        assertRefused(OversizedImages.a4WithHugeMask());
    }

    @Test
    @DisplayName("Image inline au-delà de 9 Mpx : refus avant décodage")
    void anInlineImageLargerThanTheBudgetIsRefused() throws Exception {
        assertRefused(OversizedImages.a4WithHugeInlineImage());
    }

    @Test
    @DisplayName("Image d'un motif, hors des XObject de la page : refus avant décodage")
    void anImageInsideAPatternIsRefused() throws Exception {
        assertRefused(OversizedImages.a4WithHugeImageInPattern());
    }

    @Test
    @DisplayName("Image d'une apparence d'annotation : refus avant décodage")
    void anImageInsideAnAnnotationAppearanceIsRefused() throws Exception {
        assertRefused(OversizedImages.a4WithHugeImageInAnnotation());
    }

    @Test
    @DisplayName("Image d'un masque doux d'état graphique : refus avant décodage")
    void anImageInsideAGraphicsStateSoftMaskIsRefused() throws Exception {
        assertRefused(OversizedImages.a4WithHugeImageInSoftMask());
    }

    private static void assertRefused(byte[] pdf) {
        assertThatThrownBy(() -> {
            try (PDDocument document = Loader.loadPDF(pdf)) {
                org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(3), () ->
                        BlankZone.isBlank(document, 0, new double[] {30, 30, 120, 120}));
            }
        }).isInstanceOf(BlankZone.TooLarge.class);
    }

    @Test
    @DisplayName("Image XObject au-delà de 9 Mpx : refus sans décoder ce raster, même pour une petite zone")
    void anImageLargerThanThePixelBudgetIsRefused() throws Exception {
        byte[] pdf = pageWithOversizedImage();

        assertThatThrownBy(() -> {
            try (PDDocument document = Loader.loadPDF(pdf)) {
                org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(3), () ->
                        BlankZone.isBlank(document, 0, new double[] {700, 700, 780, 740}));
            }
        }).isInstanceOf(BlankZone.TooLarge.class);
    }

    @Test
    @DisplayName("Page au-dessus du plafond, texte dans un groupe de transparence : la zone n'est pas vierge")
    void transparencyGroupTextOnAnOversizedPageIsNotBlank() throws Exception {
        float textX = 80f;
        float textY = 120f;
        byte[] pdf = pageWithTransparencyText(4_000f, textX, textY);

        try (PDDocument document = Loader.loadPDF(pdf)) {
            boolean blank = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                    BlankZone.isBlank(document, 0, new double[] {textX, textY, textX + 120, textY + 40}));
            assertThat(blank).isFalse();
        }
    }

    @Test
    @DisplayName("Flux de contenu lourd : le rendu s'interrompt au délai, sans attendre la fin du dessin")
    void aHeavyContentStreamStopsAtItsRenderBudget() throws Exception {
        byte[] pdf = heavyStream(400_000);

        try (PDDocument document = Loader.loadPDF(pdf)) {
            long start = System.nanoTime();
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(10), () ->
                    assertThatThrownBy(() -> BlankZone.isBlank(document, 0, new double[] {0, 0, 100, 100},
                            Duration.ofMillis(50))).isInstanceOf(BlankZone.TooLarge.class)
                            .hasMessageContaining("time budget"));
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        }
    }

    @Test
    @DisplayName("Page tournée : refus avant tout rendu, même avec une image trop grande (jamais lue)")
    void aRotatedPageIsRefusedBeforeAnyRendering() throws Exception {
        try (PDDocument document = Loader.loadPDF(pageWithOversizedImage())) {
            document.getPage(0).setRotation(90);

            assertThatThrownBy(() -> BlankZone.isBlank(document, 0, new double[] {10, 10, 100, 100}))
                    .isInstanceOf(IOException.class)
                    .isNotInstanceOf(BlankZone.TooLarge.class)
                    .hasMessageContaining("rotated");
        }
    }

    @Test
    @DisplayName("UserUnit > 1 : le raster reste celui de la CropBox, sans le facteur")
    void theUserUnitDoesNotScaleTheRaster() throws Exception {
        // CropBox 2 000 x 2 000 = 4 Mpx ; avec UserUnit 2 le produit serait 16 Mpx, au-dessus du plafond.
        byte[] pdf = EidTestPdfs.withBoxes(EidTestPdfs.basePdf(), new PDRectangle(2_000, 2_000),
                new PDRectangle(2_000, 2_000));
        try (PDDocument document = Loader.loadPDF(pdf)) {
            document.getPage(0).getCOSObject().setFloat(org.apache.pdfbox.cos.COSName.getPDFName("UserUnit"), 2f);

            assertThat(BlankZone.rasterPixels(document.getPage(0))).isEqualTo(4_000_000L);
            boolean blank = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(10),
                    () -> BlankZone.isBlank(document, 0, new double[] {1_000, 1_000, 1_100, 1_040}));
            assertThat(blank).isTrue();
        }
    }

    @Test
    @DisplayName("CropBox petite dans une MediaBox de 14 400 pt : le rendu est borné par la CropBox")
    void aSmallCropBoxInAMaximumMediaBoxIsBoundedByTheCropBox() throws Exception {
        byte[] pdf = EidTestPdfs.withBoxes(EidTestPdfs.basePdf(), new PDRectangle(MAX_PAGE, MAX_PAGE),
                new PDRectangle(0, 0, 200, 200));
        try (PDDocument document = Loader.loadPDF(pdf)) {
            assertThat(BlankZone.rasterPixels(document.getPage(0))).isEqualTo(40_000L);
            boolean blank = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(3),
                    () -> BlankZone.isBlank(document, 0, new double[] {10, 10, 100, 60}));
            assertThat(blank).isTrue();
        }
    }

    /** Page vierge dont le flux de contenu trace {@code operations} petits segments. */
    private static byte[] heavyStream(int operations) throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(new PDRectangle(600, 800));
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.setLineWidth(0.1f);
                content.setStrokingColor(1f, 1f, 1f);
                for (int i = 0; i < operations; i++) {
                    content.moveTo(i % 500, 10);
                    content.lineTo(i % 500 + 1, 11);
                    content.stroke();
                }
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    /** Page sous le plafond, image déclarée au-dessus : le décodage natif dépasserait 9 Mpx. */
    private static byte[] pageWithOversizedImage() throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(new PDRectangle(1_000, 1_000));
            document.addPage(page);
            BufferedImage pixels = new BufferedImage(3_001, 3_000, BufferedImage.TYPE_BYTE_GRAY);
            var image = LosslessFactory.createFromImage(document, pixels);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.drawImage(image, 0, 0, 200, 200);
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    /** Page au-dessus du plafond, encre noire dans un groupe de transparence. */
    private static byte[] pageWithTransparencyText(float pageSize, float textX, float textY) throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(new PDRectangle(pageSize, pageSize));
            document.addPage(page);
            PDTransparencyGroup group = new PDTransparencyGroup(document);
            // Boîte du formulaire à l'origine : le texte y est dedans. La translation le pose sur la page.
            group.setBBox(new PDRectangle(0, 0, 120, 40));
            group.setMatrix(AffineTransform.getTranslateInstance(textX, textY));
            group.setResources(new PDResources());
            try (PDFormContentStream form = new PDFormContentStream(group)) {
                form.setNonStrokingColor(0f, 0f, 0f);
                form.beginText();
                form.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 18);
                form.newLineAtOffset(4, 10);
                form.showText("ENCRE");
                form.endText();
            }
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.drawForm(group);
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] maxPage(byte[] pdf) {
        return EidTestPdfs.withBoxes(pdf, new PDRectangle(MAX_PAGE, MAX_PAGE), new PDRectangle(MAX_PAGE, MAX_PAGE));
    }
}
