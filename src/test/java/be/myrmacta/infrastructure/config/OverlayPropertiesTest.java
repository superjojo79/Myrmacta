package be.myrmacta.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.infrastructure.config.OverlayProperties.TrustedKey;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** TODO §163 (D-OVERLAY-TRUST) — configuration des overlays : désactivée par défaut, refus au démarrage si incohérente. */
class OverlayPropertiesTest {

    private static OverlayProperties props(boolean enabled, String directory, List<TrustedKey> keys, int concurrent, int moduleBytes, int pages) {
        return new OverlayProperties(enabled, directory, keys, List.of(), List.of(), concurrent, 1, moduleBytes, pages, 10_000, 16_777_216, 200, 67_108_864L, 65_536);
    }

    @Test
    void refusesARevokedKeyThatIsNotATrustedKey() {
        assertThatThrownBy(() -> withRevocations(List.of("K1"), List.of())).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("revoked-keys");
    }

    private static OverlayProperties withRevocations(List<String> keys, List<String> hashes) {
        return new OverlayProperties(false, "", List.of(new TrustedKey("k1", "x")), keys, hashes, 2, 1, 8_388_608, 1_024, 10_000, 16_777_216, 200, 67_108_864L, 65_536);
    }

    private static String newPublicKey() throws Exception {
        return Base64.getEncoder().encodeToString(KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded());
    }

    @Test
    void isDisabledAndEmptyByDefault() {
        OverlayProperties p = props(false, "", List.of(), 2, 8_388_608, 1_024);
        assertThat(p.enabled()).isFalse();
        assertThat(p.publicKeys()).isEmpty();
        assertThat(p.ceiling()).isEqualTo(OverlayLimits.DEFAULTS);
    }

    @Test
    void enabledNeedsADirectoryAndAtLeastOneKey() throws Exception {
        assertThatThrownBy(() -> props(true, "", List.of(new TrustedKey("k1", newPublicKey())), 2, 8_388_608, 1_024))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("directory");
        assertThatThrownBy(() -> props(true, "/var/overlays", List.of(), 2, 8_388_608, 1_024))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("trusted-keys");
        assertThat(props(true, "/var/overlays", List.of(new TrustedKey("k1", newPublicKey())), 2, 8_388_608, 1_024).publicKeys()).containsKey("k1");
    }

    @Test
    void extraPieceContentTypesDefaultToJsonAndAreNormalizedOrRefusedWhenBlank() {
        assertThat(props(false, "", List.of(), 2, 8_388_608, 1_024).extraPieceContentTypes())
                .containsExactly("application/json");
        OverlayProperties custom = new OverlayProperties(false, "", List.of(), List.of(), List.of(),
                2, 1, 8_388_608, 1_024, 10_000, 16_777_216, 200, 67_108_864L, 65_536,
                List.of(" Text/CSV ", "application/json", "text/csv"));
        assertThat(custom.extraPieceContentTypes()).containsExactly("text/csv", "application/json");
        assertThat(new OverlayProperties(false, "", List.of(), List.of(), List.of(),
                2, 1, 8_388_608, 1_024, 10_000, 16_777_216, 200, 67_108_864L, 65_536, List.of())
                .extraPieceContentTypes()).isEmpty();
        assertThatThrownBy(() -> new OverlayProperties(false, "", List.of(), List.of(), List.of(),
                2, 1, 8_388_608, 1_024, 10_000, 16_777_216, 200, 67_108_864L, 65_536, List.of(" ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("extra-piece-content-types");
    }

    @Test
    void bindsDefaultJsonAndRemovesTheExtraTypeWithAnEmptyProperty() {
        Binder defaults = new Binder(new MapConfigurationPropertySource(Map.of()));
        assertThat(defaults.bindOrCreate("app.overlays", Bindable.of(OverlayProperties.class)).extraPieceContentTypes())
                .containsExactly("application/json");

        Binder emptied = new Binder(new MapConfigurationPropertySource(
                Map.of("app.overlays.extra-piece-content-types", "")));
        assertThat(emptied.bindOrCreate("app.overlays", Bindable.of(OverlayProperties.class)).extraPieceContentTypes())
                .isEmpty();
    }

    @Test
    void refusesAKeyThatIsNotEd25519OrIsDuplicated() throws Exception {
        assertThatThrownBy(() -> props(true, "/d", List.of(new TrustedKey("k1", "bm90IGEga2V5")), 2, 8_388_608, 1_024).publicKeys())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("k1").hasMessageNotContaining("bm90");
        String key = newPublicKey();
        assertThatThrownBy(() -> props(true, "/d", List.of(new TrustedKey("k1", key), new TrustedKey("k1", key)), 2, 8_388_608, 1_024).publicKeys())
                .isInstanceOf(IllegalArgumentException.class);
        String rsa = Base64.getEncoder().encodeToString(KeyPairGenerator.getInstance("RSA").generateKeyPair().getPublic().getEncoded());
        assertThatThrownBy(() -> props(true, "/d", List.of(new TrustedKey("k2", rsa)), 2, 8_388_608, 1_024).publicKeys())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void boundsConcurrencyModuleSizeAndCeilingAtNAndNPlusOne() {
        assertThat(props(false, "", List.of(), 64, 33_554_432, 8_192).maxConcurrent()).isEqualTo(64);
        assertThat(props(false, "", List.of(), 64, 33_554_432, 8_192).maxConcurrentPerOverlay()).isEqualTo(1);
        assertThatThrownBy(() -> props(false, "", List.of(), 65, 8_388_608, 1_024)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-concurrent");
        assertThatThrownBy(() -> props(false, "", List.of(), 0, 8_388_608, 1_024)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-concurrent");
        assertThatThrownBy(() -> props(false, "", List.of(), 2, 33_554_433, 1_024)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-module-bytes");
        assertThatThrownBy(() -> props(false, "", List.of(), 2, 0, 1_024)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-module-bytes");
        assertThatThrownBy(() -> props(false, "", List.of(), 2, 8_388_608, 8_193)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ceiling");
    }

    @Test
    void boundsTheConcurrencyOfOneOverlayAtNAndNPlusOne() {
        java.util.function.IntFunction<OverlayProperties> withCap = cap -> new OverlayProperties(false, "", List.of(), List.of(), List.of(), 2, cap,
                8_388_608, 1_024, 10_000, 16_777_216, 200, 67_108_864L, 65_536);
        assertThat(withCap.apply(1).maxConcurrentPerOverlay()).isEqualTo(1);
        assertThat(withCap.apply(64).maxConcurrentPerOverlay()).isEqualTo(64);
        assertThatThrownBy(() -> withCap.apply(0)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-concurrent-per-overlay");
        assertThatThrownBy(() -> withCap.apply(65)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-concurrent-per-overlay");
    }

    @Test
    void normalizesRevokedHashesAndRefusesMalformedOnesInsteadOfIgnoringThem() {
        String upper = "ABCDEF0123456789".repeat(4);
        assertThat(withRevocations(List.of(" k1 "), List.of(" " + upper + " ")).revokedHashSet()).containsExactly(upper.toLowerCase(java.util.Locale.ROOT));
        assertThat(withRevocations(List.of(" k1 "), List.of()).revokedKeySet()).containsExactly("k1");
        for (String bad : new String[] {"", "abc", "g".repeat(64), "a".repeat(63), "a".repeat(65)}) {
            assertThatThrownBy(() -> withRevocations(List.of(), List.of(bad))).as(bad).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("revoked-hashes");
        }
        assertThatThrownBy(() -> withRevocations(List.of(" "), List.of())).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("revoked-keys");
    }
}
