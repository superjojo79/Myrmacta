package be.myrmacta.infrastructure.connector.builtin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Nom de base servant à apparier un PDF à son index (issue #189). */
class SftpPdfBaseNameTest {

    @Test
    void dropsOnlyTheLastExtensionAndLowercases() {
        assertThat(SftpPdfInboundConnector.baseName("Dossier.PDF")).isEqualTo("dossier");
        assertThat(SftpPdfInboundConnector.baseName("a.b.json")).isEqualTo("a.b");
        assertThat(SftpPdfInboundConnector.baseName("SansExtension")).isEqualTo("sansextension");
    }

    @Test
    void aLeadingDotIsAnEmptyBaseNameNotTheWholeName() {
        assertThat(SftpPdfInboundConnector.baseName(".pdf")).isEmpty();
        assertThat(SftpPdfInboundConnector.baseName(".json")).isEmpty();
        assertThat(SftpPdfInboundConnector.baseName("x.")).isEqualTo("x");
    }
}
