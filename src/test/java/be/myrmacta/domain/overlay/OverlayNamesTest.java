package be.myrmacta.domain.overlay;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.overlay.model.OverlayNames;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** TODO §163 (D-OVERLAY-HOST-API) — noms de dépôt acceptés d'un overlay : relatifs, sans remontée, bornés. */
class OverlayNamesTest {

    @ParameterizedTest
    @ValueSource(strings = {"a", "out/echo.txt", "text/rapport.docx.txt", "a/b/c/d.bin", "é/ü.txt", "..a", "a..b", ".hidden", "rapport (1).docx", "a b/c d.txt"})
    void acceptsPlainRelativeNames(String name) {
        assertThat(OverlayNames.isSafeDepositName(name)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/abs", "../x", "a/../x", "a/./b", "./a", "a//b", "a/", "a\\b", "..\\x", "C:/x", "a:b", "a\0b", "a/..", "..", "a.", "a /b", "a/b ", "a/b.", "a\nb", "a\tb", "a\u202eb", "a\u200bb", "a\u2028b", "a\u007fb", "a\ue000b"})
    void refusesSlipAndAmbiguousNames(String name) {
        assertThat(OverlayNames.isSafeDepositName(name)).isFalse();
    }

    @Test
    void refusesNullAndBoundsTheLength() {
        assertThat(OverlayNames.isSafeDepositName(null)).isFalse();
        assertThat(OverlayNames.isSafeDepositName(atLength(OverlayNames.MAX_LENGTH))).isTrue();
        assertThat(OverlayNames.isSafeDepositName(atLength(OverlayNames.MAX_LENGTH + 1))).isFalse();
    }

    /** Segments of 100 characters separated by '/', padded to exactly {@code length}. */
    private static String atLength(int length) {
        StringBuilder b = new StringBuilder();
        while (b.length() < length) {
            if (b.length() > 0) {
                b.append('/');
            }
            b.append("a".repeat(Math.min(OverlayNames.MAX_SEGMENT_LENGTH, length - b.length())));
        }
        return b.toString();
    }

    @Test
    void boundsEachSegmentAtNAndNPlusOne() {
        assertThat(OverlayNames.isSafeDepositName("a/" + "b".repeat(OverlayNames.MAX_SEGMENT_LENGTH))).isTrue();
        assertThat(OverlayNames.isSafeDepositName("a/" + "b".repeat(OverlayNames.MAX_SEGMENT_LENGTH + 1))).isFalse();
    }

    @Test
    void namesThatDifferOnlyByCaseOrUnicodeNormalizationCollide() {
        assertThat(OverlayNames.collisionKey("Out/Echo.TXT")).isEqualTo(OverlayNames.collisionKey("out/echo.txt"));
        assertThat(OverlayNames.collisionKey("caf\u00e9.txt")).isEqualTo(OverlayNames.collisionKey("cafe\u0301.txt"));
        assertThat(OverlayNames.collisionKey("a.txt")).isNotEqualTo(OverlayNames.collisionKey("b.txt"));
    }
}
