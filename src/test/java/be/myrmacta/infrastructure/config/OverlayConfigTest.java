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

    @Test
    void theInitialLoadReadsTheDirectoryOnceTheStoreIsReadyAndHonoursStoredRevocations(@TempDir Path dir) throws Exception {
        java.security.KeyPair key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] wasm;
        try (var in = OverlayConfigTest.class.getResourceAsStream("/overlay/probe.wasm")) {
            wasm = in.readAllBytes();
        }
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(wasm));
        byte[] manifest = ("{\"id\":\"probe\",\"version\":\"1.0.0\",\"apiVersion\":1,\"signer\":\"k1\",\"wasmSha256\":\"" + hash + "\"}")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        java.security.Signature sig = java.security.Signature.getInstance("Ed25519");
        sig.initSign(key.getPrivate());
        sig.update(be.myrmacta.infrastructure.overlay.OverlayPackageVerifier.signedMessage(manifest));
        Path pkg = java.nio.file.Files.createDirectories(dir.resolve("probe"));
        java.nio.file.Files.write(pkg.resolve("overlay.json"), manifest);
        java.nio.file.Files.write(pkg.resolve("overlay.wasm"), wasm);
        java.nio.file.Files.write(pkg.resolve("overlay.sig"), sig.sign());
        OverlayProperties p = new OverlayProperties(true, dir.toString(),
                List.of(new TrustedKey("k1", Base64.getEncoder().encodeToString(key.getPublic().getEncoded()))), List.of(), List.of(),
                2, 1, 8_388_608, 1_024, 10_000, 16_777_216, 200, 67_108_864L, 65_536);
        java.util.Set<String> storedHashes = new java.util.HashSet<>();
        be.myrmacta.domain.overlay.port.out.OverlayRevocationStore store = new be.myrmacta.domain.overlay.port.out.OverlayRevocationStore() {
            @Override public java.util.Set<String> keys() { return java.util.Set.of(); }
            @Override public java.util.Set<String> hashes() { return storedHashes; }
            @Override public void addKey(String keyId) {}
            @Override public void addHash(String sha256) { storedHashes.add(sha256); }
        };
        OverlayConfig config = new OverlayConfig();
        try (ChicoryOverlayRuntime rt = config.overlayRuntimePort(p)) {
            assertThat(rt.installed()).isEmpty();
            config.overlayInitialLoad(p, config.overlayAdministrator(p, rt, store)).afterSingletonsInstantiated();
            assertThat(rt.installed()).hasSize(1);
        }
        storedHashes.add(hash);
        try (ChicoryOverlayRuntime rt = config.overlayRuntimePort(p)) {
            config.overlayInitialLoad(p, config.overlayAdministrator(p, rt, store)).afterSingletonsInstantiated();
            assertThat(rt.installed()).isEmpty();
        }
    }

    @Test
    void theInitialLoadDoesNothingWhenDisabled() throws Exception {
        OverlayConfig config = new OverlayConfig();
        OverlayProperties p = props(false, "/does/not/exist");
        try (ChicoryOverlayRuntime rt = config.overlayRuntimePort(p)) {
            config.overlayInitialLoad(p, config.overlayAdministrator(p, rt, org.mockito.Mockito.mock(be.myrmacta.domain.overlay.port.out.OverlayRevocationStore.class)))
                    .afterSingletonsInstantiated();
            assertThat(rt.installed()).isEmpty();
        }
    }
}
