package be.myrmacta.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UiRendererConfigTest {


    @TempDir
    Path dir;

    private final UiRendererConfig config = new UiRendererConfig();

    private UiRendererProperties props(String dir, String js, String css, int max) {
        return new UiRendererProperties(dir, js, css, max);
    }

    @Test
    void noDirectoryMeansNoRenderer() {
        assertThat(config.uiRendererAssets(props("", "", "", 4096)).available()).isFalse();
    }

    @Test
    void readsBothFilesAndChecksTheirHashes() throws Exception {
        Files.writeString(dir.resolve("renderer.js"), "export {}");
        Files.writeString(dir.resolve("renderer.css"), "body{}");
        var assets = config.uiRendererAssets(props(dir.toString(), "", "", 4096));
        assertThat(assets.available()).isTrue();
        assertThat(new String(assets.js())).isEqualTo("export {}");
        assertThat(assets.jsEtag()).hasSize(64);
        var ok = config.uiRendererAssets(props(dir.toString(), assets.jsEtag().toUpperCase(), assets.cssEtag(), 4096));
        assertThat(ok.available()).isTrue();
        assertThatThrownBy(() -> config.uiRendererAssets(props(dir.toString(), "0".repeat(64), "", 4096)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("renderer.js").hasMessageContaining("SHA-256");
        assertThatThrownBy(() -> config.uiRendererAssets(props(dir.toString(), "", "0".repeat(64), 4096)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("renderer.css");
    }

    @Test
    void aMissingFileOrOneOverTheBoundRefusesTheStartup() throws Exception {
        Files.writeString(dir.resolve("renderer.js"), "x".repeat(1024));
        assertThatThrownBy(() -> config.uiRendererAssets(props(dir.toString(), "", "", 4096)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("renderer.css");
        Files.writeString(dir.resolve("renderer.css"), "x".repeat(1024));
        assertThat(config.uiRendererAssets(props(dir.toString(), "", "", 1024)).available()).isTrue();
        Files.writeString(dir.resolve("renderer.css"), "x".repeat(1025));
        assertThatThrownBy(() -> config.uiRendererAssets(props(dir.toString(), "", "", 1024)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("max-bytes");
    }

    @Test
    void aSymbolicLinkIsNotFollowed() throws Exception {
        Path target = Files.writeString(Files.createTempFile("renderer", ".js"), "x");
        Files.createSymbolicLink(dir.resolve("renderer.js"), target);
        Files.writeString(dir.resolve("renderer.css"), "x");
        assertThatThrownBy(() -> config.uiRendererAssets(props(dir.toString(), "", "", 4096))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void propertiesRefuseABadHashOrBound() {
        assertThatThrownBy(() -> props("", "zz", "", 4096)).hasMessageContaining("sha256-js");
        assertThatThrownBy(() -> props("", "", "abc", 4096)).hasMessageContaining("sha256-css");
        assertThatThrownBy(() -> props("", "", "", 1023)).hasMessageContaining("max-bytes");
        assertThatThrownBy(() -> props("", "", "", 16 * 1024 * 1024 + 1)).hasMessageContaining("max-bytes");
        assertThat(props(" /x ", "", "", 16 * 1024 * 1024).dir()).isEqualTo("/x");
    }
}
