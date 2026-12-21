package be.myrmacta.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.infrastructure.config.OverlayProperties.TrustedKey;
import be.myrmacta.infrastructure.overlay.ChicoryOverlayRuntime;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TODO §163 (D-OVERLAY-RUNTIME) — câblage des overlays : inerte par défaut, démarrage refusé si le répertoire n'existe pas. */
class OverlayConfigTest {

    private static OverlayProperties props(boolean enabled, String directory) throws Exception {
        String key = Base64.getEncoder().encodeToString(KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded());
        return new OverlayProperties(enabled, directory, enabled ? List.of(new TrustedKey("k1", key)) : List.of(), List.of(), List.of(),
                2, 1, 8_388_608, 1_024, 10_000, 16_777_216, 200, 67_108_864L, 65_536);
    }

    @Test
    void isInertWhenDisabledAndNeverTouchesTheDirectory() throws Exception {
        try (ChicoryOverlayRuntime rt = new OverlayConfig().overlayRuntimePort(props(false, "/does/not/exist"))) {
            assertThat(rt.installed()).isEmpty();
        }
    }

    @Test
    void startsWithAnEmptyExistingDirectory(@TempDir Path dir) throws Exception {
        try (ChicoryOverlayRuntime rt = new OverlayConfig().overlayRuntimePort(props(true, dir.toString()))) {
            assertThat(rt.installed()).isEmpty();
        }
    }

    @Test
    void refusesToStartWhenEnabledWithAMissingDirectory(@TempDir Path dir) throws Exception {
        OverlayProperties p = props(true, dir.resolve("absent").toString());
        assertThatThrownBy(() -> new OverlayConfig().overlayRuntimePort(p)).isInstanceOf(IllegalStateException.class).hasMessageContaining("directory");
    }
}
