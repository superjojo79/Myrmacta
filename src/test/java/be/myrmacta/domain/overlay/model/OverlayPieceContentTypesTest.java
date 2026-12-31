package be.myrmacta.domain.overlay.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** TODO §200 (D-OVERLAY-PIECES) — type de contenu déduit de l'extension, casse ignorée, inconnu refusé. */
class OverlayPieceContentTypesTest {

    @Test
    void mapsKnownExtensionsRegardlessOfCaseAndDirectory() {
        assertThat(OverlayPieceContentTypes.ofDepositName("out/rapport.PDF")).contains("application/pdf");
        assertThat(OverlayPieceContentTypes.ofDepositName("photo.jpeg")).contains("image/jpeg");
        assertThat(OverlayPieceContentTypes.ofDepositName("photo.jpg")).contains("image/jpeg");
        assertThat(OverlayPieceContentTypes.ofDepositName("img/logo.png")).contains("image/png");
        assertThat(OverlayPieceContentTypes.ofDepositName("text/note.txt")).contains("text/plain");
        assertThat(OverlayPieceContentTypes.ofDepositName("metadata.json")).contains("application/json");
        assertThat(OverlayPieceContentTypes.ofDepositName("a/b/c.docx"))
                .contains("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        assertThat(OverlayPieceContentTypes.ofDepositName("a/b/c.xlsx"))
                .contains("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        assertThat(OverlayPieceContentTypes.ofDepositName("a/b/c.pptx"))
                .contains("application/vnd.openxmlformats-officedocument.presentationml.presentation");
    }

    @Test
    void rejectsUnknownMissingOrEmptyExtensions() {
        assertThat(OverlayPieceContentTypes.ofDepositName("out/archive.bin")).isEmpty();
        assertThat(OverlayPieceContentTypes.ofDepositName("out/rapport.pdf.exe")).isEmpty();
        assertThat(OverlayPieceContentTypes.ofDepositName("out/sans-extension")).isEmpty();
        assertThat(OverlayPieceContentTypes.ofDepositName("out/fin.")).isEmpty();
        assertThat(OverlayPieceContentTypes.ofDepositName(null)).isEmpty();
    }

    @Test
    void keepsOnlyTheLastSegmentAsDownloadFilename() {
        assertThat(OverlayPieceContentTypes.filenameOf("text/sous/note.txt")).isEqualTo("note.txt");
        assertThat(OverlayPieceContentTypes.filenameOf("note.txt")).isEqualTo("note.txt");
    }
}
