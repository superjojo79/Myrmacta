package be.myrmacta.domain.overlay;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.overlay.model.OverlayNames;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** TODO §163 (D-OVERLAY-HOST-API) — noms de dépôt acceptés d'un overlay : relatifs, sans remontée, bornés. */
class OverlayNamesTest {

    @ParameterizedTest
    @ValueSource(strings = {"a", "out/echo.txt", "text/rapport.docx.txt", "a/b/c/d.bin", "é/ü.txt", "..a", "a..b", ".hidden"})
    void acceptsPlainRelativeNames(String name) {
        assertThat(OverlayNames.isSafeDepositName(name)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/abs", "../x", "a/../x", "a/./b", "./a", "a//b", "a/", "a\\b", "..\\x", "C:/x", "a:b", "a\0b", "a/..", ".."})
    void refusesSlipAndAmbiguousNames(String name) {
        assertThat(OverlayNames.isSafeDepositName(name)).isFalse();
    }

    @Test
    void refusesNullAndBoundsTheLength() {
        assertThat(OverlayNames.isSafeDepositName(null)).isFalse();
        assertThat(OverlayNames.isSafeDepositName("a".repeat(OverlayNames.MAX_LENGTH))).isTrue();
        assertThat(OverlayNames.isSafeDepositName("a".repeat(OverlayNames.MAX_LENGTH + 1))).isFalse();
    }
}
