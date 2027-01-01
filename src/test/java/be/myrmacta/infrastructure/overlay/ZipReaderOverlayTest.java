package be.myrmacta.infrastructure.overlay;

import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.sha256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.overlay.model.OverlayFailure;
import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.model.OverlayResult;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * TODO §163 — overlay ZIP de démonstration : le module Rust est réellement exécuté par Chicory.
 *
 * <p>Chaque refus métier doit rendre un résultat {@code ok:false} et aucun dépôt. Les corpus sont
 * générés par {@code src/test/overlay-fixtures/zip-reader/gen_corpus.py} ; le wasm est versionné.
 */
class ZipReaderOverlayTest {

    private static final OverlayLimits LIMITS = new OverlayLimits(
            2_048, // 128 Mio
            5_000,
            12 * 1024 * 1024, // ZIP brut ou enveloppe JSON/base64
            512,
            40L * 1024 * 1024,
            64 * 1024);

    private static final byte[] WASM = resource("/overlay/zip-reader/zip-reader.wasm");
    private static final byte[] VALID_ZIP = corpus("valid.zip");
    private static final byte[] VALID_BASE64 = corpus("valid-base64.json");

    private static ChicoryOverlayRuntime sharedRuntime;

    private static byte[] resource(String path) {
        try (InputStream in = ZipReaderOverlayTest.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("ressource absente : " + path);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] corpus(String name) {
        return resource("/overlay/zip-reader/corpus/" + name);
    }

    private static ChicoryOverlayRuntime runtime(OverlayLimits limits) {
        ChicoryOverlayRuntime runtime = new ChicoryOverlayRuntime(1);
        VerifiedOverlay overlay = new VerifiedOverlay(
                new OverlayManifest("zip-reader", "1.0.0", 1, "demo", sha256(WASM),
                        "Extraction bornée d'un ZIP de démonstration", limits),
                WASM);
        runtime.load(overlay);
        return runtime;
    }

    private static synchronized ChicoryOverlayRuntime sharedRuntime() {
        if (sharedRuntime == null) {
            sharedRuntime = runtime(LIMITS);
        }
        return sharedRuntime;
    }

    @AfterAll
    static void closeRuntime() {
        if (sharedRuntime != null) {
            sharedRuntime.close();
        }
    }

    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String result(byte[] input) {
        return text(sharedRuntime().invoke("zip-reader", input).result());
    }

    private static void assertRefusal(OverlayResult result, String code) {
        assertThat(text(result.result()))
                .as("résultat d'un refus métier")
                .contains("\"ok\":false")
                .contains("\"code\":\"" + code + "\"");
        assertThat(result.deposits()).as("aucun dépôt sur un refus").isEmpty();
    }

    @Test
    void validZip_extractsTextImagesAndExif_withoutCoordinates() {
        OverlayResult result = sharedRuntime().invoke("zip-reader", VALID_ZIP);
        String json = text(result.result());
        assertThat(json).contains("\"ok\":true").contains("\"width\":1200").contains("\"height\":900");
        assertThat(json).contains("\"width\":640").contains("\"height\":480").contains("\"gps\":true");
        assertThat(json).doesNotContain("GPSLatitude").doesNotContain("GPSLongitude").doesNotContain("latitude");
        assertThat(result.deposits()).extracting(d -> d.name()).contains(
                "metadata.json", "photo.png", "photo.jpg", "word/notice.docx", "docs/facture.pdf",
                "text/word/notice.docx.txt", "text/docs/facture.pdf.txt");
        assertThat(result.deposits())
                .filteredOn(d -> d.name().equals("text/word/notice.docx.txt"))
                .singleElement()
                .satisfies(d -> assertThat(text(d.content())).contains("Bonjour ZIP"));
        assertThat(result.deposits())
                .filteredOn(d -> d.name().equals("text/docs/facture.pdf.txt"))
                .singleElement()
                .satisfies(d -> assertThat(text(d.content())).contains("Facture 2026"));
    }

    @Test
    void jsonBase64Envelope_isAcceptedForTheBpmnPath() {
        OverlayResult raw = sharedRuntime().invoke("zip-reader", VALID_BASE64);
        assertThat(text(raw.result())).contains("\"ok\":true");
        assertThat(raw.deposits()).hasSize(7);
    }

    @Test
    void zipSlip_isRefusedBeforeAnyDeposit() {
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("zip-slip.zip")), "ZIP_SLIP");
    }

    @Test
    void declaredAndLyingBombs_areRefusedByBusinessRulesNotTimeout() {
        for (String name : new String[] {"bomb-declared.zip", "bomb-lying.zip"}) {
            long start = System.nanoTime();
            OverlayResult result = sharedRuntime().invoke("zip-reader", corpus(name));
            assertRefusal(result, "ZIP_BOMB");
            if (name.equals("bomb-lying.zip")) {
                assertThat(text(result.result()))
                        .contains("taille réelle")
                        .contains("différente de sa taille déclarée");
            }
            assertThat(System.nanoTime() - start).isLessThan(5_000_000_000L);
        }
    }

    @Test
    void tooManyEntries_areRefusedBeforeAnyDeposit() {
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("too-many.zip")), "ZIP_TOO_MANY");
    }

    @Test
    void docxXxeAndBomb_areRefusedBeforeAnyDeposit() {
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("docx-xxe.zip")), "DOCX_XXE");
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("docx-bomb.zip")), "DOCX_BOMB");
    }

    @Test
    void pdfFlateBomb_isRefusedByTheStreamPrecheck_notByTimeout() {
        long start = System.nanoTime();
        OverlayResult result = sharedRuntime().invoke("zip-reader", corpus("pdf-flate-bomb.zip"));
        assertRefusal(result, "PDF_STREAM_BOMB");
        assertThat(System.nanoTime() - start).isLessThan(5_000_000_000L);
    }

    @Test
    void oversizedImageDimensions_areRefusedBeforeAnyDeposit() {
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("image-large.zip")), "IMAGE_TOO_LARGE");
    }

    @Test
    void invalidOrMissingMetadataAndUnexpectedTypes_areRefusedBeforeAnyDeposit() {
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("bad-json.zip")), "JSON_INVALID");
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("no-metadata.zip")), "ZIP_NO_METADATA");
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("unexpected-type.zip")), "ZIP_UNEXPECTED_TYPE");
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("pdf-corrupt.zip")), "PDF_CORRUPT");
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("duplicate.zip")), "ZIP_DUPLICATE");
    }

    @Test
    void emptyExtractedText_isNotDeposited() {
        for (String name : new String[] {"docx-empty.zip", "pdf-empty.zip"}) {
            OverlayResult result = sharedRuntime().invoke("zip-reader", corpus(name));
            assertThat(text(result.result()))
                    .contains("\"ok\":true")
                    .contains("\"text\":[]")
                    .contains("\"textExtracted\":false");
            assertThat(result.deposits())
                    .as("aucun texte vide déposé pour " + name)
                    .noneMatch(d -> d.name().startsWith("text/"));
        }
    }

    @Test
    void utf16PdfText_isNormalizedWithoutNulBeforeDeposit() {
        OverlayResult result = sharedRuntime().invoke("zip-reader", corpus("pdf-utf16-nul.zip"));
        assertThat(text(result.result())).contains("\"ok\":true");
        assertThat(result.deposits())
                .filteredOn(d -> d.name().equals("text/docs/facture.pdf.txt"))
                .singleElement()
                .satisfies(d -> {
                    String extracted = text(d.content());
                    assertThat(extracted).contains("Facture UTF-16").contains("A B");
                    assertThat(d.content()).doesNotContain((byte) 0);
                });
    }

    @Test
    void depositNames_followHostUtf16UnicodeAndPrefixRules() {
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("name-format.zip")), "ZIP_SLIP");
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("name-unassigned.zip")), "ZIP_SLIP");
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("name-utf16-long.zip")), "ZIP_SLIP");
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("name-prefix.zip")), "ZIP_DUPLICATE");
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("name-generated-long.zip")), "ZIP_SLIP");
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("name-generated-collision.zip")), "ZIP_DUPLICATE");
    }

    @Test
    void pdfDeclaredPageCount_isRefusedBeforePageTreeReading() {
        assertRefusal(sharedRuntime().invoke("zip-reader", corpus("pdf-pages.zip")), "PDF_TOO_MANY_PAGES");
    }

    @Test
    void successfulCall_staysWithinAllManifestCeilings() {
        OverlayResult result = sharedRuntime().invoke("zip-reader", VALID_ZIP);
        assertThat(result.result().length).isLessThanOrEqualTo(LIMITS.maxResultBytes());
        assertThat(result.deposits().size()).isLessThanOrEqualTo(LIMITS.maxDeposits());
        assertThat(result.deposits().stream().mapToLong(d -> d.content().length).sum())
                .isLessThanOrEqualTo(LIMITS.maxDepositBytes());
        assertThat(VALID_BASE64.length).isLessThanOrEqualTo(LIMITS.maxInputBytes());
        assertThat(WASM.length).isLessThanOrEqualTo(8 * 1024 * 1024); // plafond du paquet de démonstration
    }

    @Test
    void base64Input_isAcceptedAtTheConfiguredLimitAndRefusedOneByteAbove() {
        try (ChicoryOverlayRuntime atLimit = runtime(new OverlayLimits(
                2_048, 5_000, VALID_BASE64.length, 512, 40L * 1024 * 1024, 64 * 1024))) {
            assertThat(text(atLimit.invoke("zip-reader", VALID_BASE64).result())).contains("\"ok\":true");
        }
        try (ChicoryOverlayRuntime above = runtime(new OverlayLimits(
                2_048, 5_000, VALID_BASE64.length - 1, 512, 40L * 1024 * 1024, 64 * 1024))) {
            assertThatThrownBy(() -> above.invoke("zip-reader", VALID_BASE64))
                    .isInstanceOf(OverlayFailure.class)
                    .satisfies(e -> assertThat(((OverlayFailure) e).code()).isEqualTo(OverlayFailure.Code.INPUT_TOO_LARGE));
        }
    }

    /** Le gabarit non signé livré aux opérateurs ne doit pas dériver du wasm versionné ni des plafonds testés. */
    @Test
    @SuppressWarnings("unchecked")
    void overlayTemplate_matchesTheVersionedWasmAndLimits() {
        Map<String, Object> manifest = JsonMapper.builder().build()
                .readValue(resource("/overlay/zip-reader/overlay.json"), Map.class);
        assertThat(manifest)
                .containsEntry("id", "zip-reader")
                .containsEntry("version", "1.0.0")
                .containsEntry("apiVersion", 1)
                .containsEntry("wasmSha256", sha256(WASM));
        Map<String, Number> limits = (Map<String, Number>) manifest.get("limits");
        assertThat(new OverlayLimits(
                limits.get("memoryPages").intValue(),
                limits.get("timeoutMillis").longValue(),
                limits.get("maxInputBytes").intValue(),
                limits.get("maxDeposits").intValue(),
                limits.get("maxDepositBytes").longValue(),
                limits.get("maxResultBytes").intValue())).isEqualTo(LIMITS);
    }
}
