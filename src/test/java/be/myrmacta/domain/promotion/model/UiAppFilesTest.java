package be.myrmacta.domain.promotion.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.promotion.model.doc.ConfigDocs.UiAppDoc;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Interface applicative d'un bundle : chemins sûrs, bornes de nombre et de taille, ordre canonique. */
class UiAppFilesTest {

    @Test
    void saneRelativePathsAreAccepted() {
        for (String p : List.of("app.yaml", "screens/arrivee.yaml", "i18n/fr.yaml", "a/b/c/d/e.yaml", "theme-1_x.v2.yaml")) {
            assertThatCode(() -> UiAppFiles.requireSafePath(p)).as(p).doesNotThrowAnyException();
        }
    }

    @Test
    void hostilePathsAreRefused() {
        for (String p : List.of("", "/etc/passwd", "../x", "a/../x", "a//b", "a/", "./a", "a/./b", "a\\b", "C:/x", ".hidden", "a/.hidden",
                "a b", "a\u0000b", "é.yaml", "a/b/c/d/e/f/g/h/i.yaml", "x".repeat(UiAppFiles.MAX_PATH_CHARS + 1))) {
            assertThatThrownBy(() -> UiAppFiles.requireSafePath(p)).as(p).isInstanceOf(InvalidBundleException.class);
        }
        assertThatCode(() -> UiAppFiles.requireSafePath("x".repeat(UiAppFiles.MAX_PATH_CHARS))).doesNotThrowAnyException();
    }

    @Test
    void theDocSortsItsFilesAndCopiesThem() {
        Map<String, String> source = new LinkedHashMap<>();
        source.put("screens/b.yaml", "b");
        source.put("app.yaml", "a");
        UiAppDoc doc = new UiAppDoc(source);
        source.put("late.yaml", "x");
        assertThat(doc.files().keySet()).containsExactly("app.yaml", "screens/b.yaml");
    }

    @Test
    void anEmptyAppAndNullValuesAreRefused() {
        assertThatThrownBy(() -> new UiAppDoc(Map.of())).isInstanceOf(InvalidBundleException.class);
        Map<String, String> nul = new LinkedHashMap<>();
        nul.put("app.yaml", null);
        assertThatThrownBy(() -> new UiAppDoc(nul)).isInstanceOf(InvalidBundleException.class);
    }

    @Test
    void fileCountBoundsAreExact() {
        Map<String, String> atMax = new LinkedHashMap<>();
        for (int i = 0; i < UiAppFiles.MAX_FILES; i++) {
            atMax.put("f" + i + ".yaml", "");
        }
        assertThatCode(() -> new UiAppDoc(atMax)).doesNotThrowAnyException();
        Map<String, String> over = new LinkedHashMap<>(atMax);
        over.put("one-more.yaml", "");
        assertThatThrownBy(() -> new UiAppDoc(over)).isInstanceOf(InvalidBundleException.class).hasMessageContaining("at most");
    }

    @Test
    void fileSizeAndTotalBoundsAreExact() {
        String atMax = "x".repeat(UiAppFiles.MAX_FILE_BYTES);
        assertThatCode(() -> new UiAppDoc(Map.of("a.yaml", atMax))).doesNotThrowAnyException();
        assertThatThrownBy(() -> new UiAppDoc(Map.of("a.yaml", atMax + "x"))).isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("exceeds");
        int perFile = UiAppFiles.MAX_TOTAL_BYTES / 8;
        Map<String, String> full = new LinkedHashMap<>();
        for (int i = 0; i < 8; i++) {
            full.put("f" + i + ".yaml", "x".repeat(perFile));
        }
        assertThatCode(() -> new UiAppDoc(full)).doesNotThrowAnyException();
        full.put("g.yaml", "y");
        assertThatThrownBy(() -> new UiAppDoc(full)).isInstanceOf(InvalidBundleException.class).hasMessageContaining("exceeds");
    }

    @Test
    void multiByteContentCountsInBytes() {
        String oneOver = "é".repeat(UiAppFiles.MAX_FILE_BYTES / 2) + "x";
        assertThatThrownBy(() -> new UiAppDoc(Map.of("a.yaml", oneOver))).isInstanceOf(InvalidBundleException.class);
    }
}
