package be.myrmacta.infrastructure.signature.eid;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.infrastructure.signature.SignatureAnchors;
import be.myrmacta.infrastructure.signature.SignatureAnchors.AnchorBox;
import be.myrmacta.infrastructure.signature.eid.EidTestPdfs.Anchor;
import java.time.Duration;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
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

    private static byte[] maxPage(byte[] pdf) {
        return EidTestPdfs.withBoxes(pdf, new PDRectangle(MAX_PAGE, MAX_PAGE), new PDRectangle(MAX_PAGE, MAX_PAGE));
    }
}
