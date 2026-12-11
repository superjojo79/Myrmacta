package be.myrmacta.domain.overlay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** TODO §163 (D-OVERLAY-PACKAGE) — le manifeste d'un overlay ne s'accepte qu'entièrement valide. */
class OverlayManifestTest {

    private static final String SHA = "a".repeat(64);

    private static OverlayManifest of(String id, String version, int api, String signer, String sha, String description) {
        return new OverlayManifest(id, version, api, signer, sha, description, OverlayLimits.DEFAULTS);
    }

    @Test
    void buildsAValidManifest() {
        OverlayManifest m = of("zip-intake", "1.2.3", 1, "acme-2026", SHA, "Lot de ZIP");
        assertThat(m.id()).isEqualTo("zip-intake");
        assertThat(m.limits()).isEqualTo(OverlayLimits.DEFAULTS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "A", "a", "-ab", "ab_c", "ab c", "../x", "é"})
    void refusesMalformedIds(String id) {
        assertThatThrownBy(() -> of(id, "1.0.0", 1, "k1", SHA, "")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("id");
    }

    @Test
    void boundsTheIdLength() {
        assertThat(of("a" + "b".repeat(63), "1.0.0", 1, "k1", SHA, "").id()).hasSize(64);
        assertThatThrownBy(() -> of("a" + "b".repeat(64), "1.0.0", 1, "k1", SHA, "")).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "1", "1.0", "v1.0.0", "1.0.0.0", "1.0.x", "01.0.0", "1.0.0-"})
    void refusesNonSemanticVersions(String v) {
        assertThatThrownBy(() -> of("zip-intake", v, 1, "k1", SHA, "")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("version");
    }

    @Test
    void acceptsPreReleaseVersions() {
        assertThat(of("zip-intake", "1.0.0-rc.1", 1, "k1", SHA, "").version()).isEqualTo("1.0.0-rc.1");
    }

    @Test
    void onlyHostApiVersionOneExists() {
        assertThatThrownBy(() -> of("zip-intake", "1.0.0", 0, "k1", SHA, "")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("apiVersion");
        assertThatThrownBy(() -> of("zip-intake", "1.0.0", 2, "k1", SHA, "")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("apiVersion");
    }

    @Test
    void refusesABadHashOrSigner() {
        assertThatThrownBy(() -> of("zip-intake", "1.0.0", 1, "k1", "A".repeat(64), "")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("wasmSha256");
        assertThatThrownBy(() -> of("zip-intake", "1.0.0", 1, "k1", "a".repeat(63), "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> of("zip-intake", "1.0.0", 1, "k1", "a".repeat(65), "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> of("zip-intake", "1.0.0", 1, "", SHA, "")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("signer");
        assertThatThrownBy(() -> of("zip-intake", "1.0.0", 1, null, SHA, "")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void boundsTheDescription() {
        assertThat(of("zip-intake", "1.0.0", 1, "k1", SHA, "d".repeat(200)).description()).hasSize(200);
        assertThatThrownBy(() -> of("zip-intake", "1.0.0", 1, "k1", SHA, "d".repeat(201))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("description");
        assertThat(of("zip-intake", "1.0.0", 1, "k1", SHA, null).description()).isEmpty();
    }
}
