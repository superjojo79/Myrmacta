package be.myrmacta.infrastructure.overlay;

import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.manifest;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.newKey;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.probeWasm;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.sha256;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.sign;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.overlay.model.OverlayRescan;
import be.myrmacta.domain.overlay.port.out.OverlayRevocationStore;
import be.myrmacta.infrastructure.config.OverlayProperties;
import be.myrmacta.infrastructure.config.OverlayProperties.TrustedKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TODO §163 (D-OVERLAY-ADMIN) — relecture du répertoire, retrait, révocations de la base et de la configuration. */
class OverlayAdministratorTest {

    private final KeyPair acme = newKey();
    private final byte[] wasm = probeWasm();
    private final Set<String> storedKeys = new TreeSet<>();
    private final Set<String> storedHashes = new TreeSet<>();
    private final OverlayRevocationStore store = new OverlayRevocationStore() {
        @Override public Set<String> keys() { return storedKeys; }
        @Override public Set<String> hashes() { return storedHashes; }
        @Override public void addKey(String keyId) { storedKeys.add(keyId); }
        @Override public void addHash(String sha256) { storedHashes.add(sha256); }
    };
    private ChicoryOverlayRuntime runtime;
    private OverlayAdministrator admin;
    @TempDir Path root;

    @BeforeEach
    void setUp() {
        runtime = new ChicoryOverlayRuntime(2);
        admin = new OverlayAdministrator(properties(true, List.of()), runtime, store);
    }

    @AfterEach
    void tearDown() {
        runtime.close();
    }

    private OverlayProperties properties(boolean enabled, List<String> revokedHashes) {
        String key = Base64.getEncoder().encodeToString(acme.getPublic().getEncoded());
        return new OverlayProperties(enabled, root.toString(), List.of(new TrustedKey("acme", key)), List.of(), revokedHashes,
                2, 1, 8_388_608, 1_024, 10_000, 16_777_216, 200, 67_108_864L, 65_536);
    }

    private void install(String id) throws IOException {
        install(id, "1.0.0");
    }

    private void install(String id, String version) throws IOException {
        Path d = Files.createDirectories(root.resolve(id));
        byte[] m = new String(manifest(id, "acme", sha256(wasm)), StandardCharsets.UTF_8).replace("\"1.0.0\"", "\"" + version + "\"")
                .getBytes(StandardCharsets.UTF_8);
        Files.write(d.resolve("overlay.json"), m);
        Files.write(d.resolve("overlay.wasm"), wasm);
        Files.write(d.resolve("overlay.sig"), sign(acme, m));
    }

    @Test
    void loadsNewPackagesAndLeavesIdenticalOnesAlone() throws IOException {
        install("probe");
        OverlayRescan first = admin.rescan();
        assertThat(first.loaded()).containsExactly("probe");
        OverlayRescan second = admin.rescan();
        assertThat(second.loaded()).isEmpty();
        assertThat(second.unchanged()).containsExactly("probe");
        assertThat(second.removed()).isEmpty();
        assertThat(runtime.installed()).hasSize(1);
    }

    @Test
    void picksUpAPackageAddedAfterStartup() throws IOException {
        assertThat(admin.rescan().loaded()).isEmpty();
        install("probe");
        assertThat(admin.rescan().loaded()).containsExactly("probe");
    }

    @Test
    void removesAnOverlayWhoseFolderDisappeared() throws IOException {
        install("probe");
        admin.rescan();
        for (String f : new String[] {"overlay.json", "overlay.wasm", "overlay.sig"}) {
            Files.delete(root.resolve("probe").resolve(f));
        }
        Files.delete(root.resolve("probe"));
        OverlayRescan result = admin.rescan();
        assertThat(result.removed()).containsExactly("probe");
        assertThat(runtime.installed()).isEmpty();
    }

    @Test
    void neverReplacesALoadedOverlayInPlace() throws IOException {
        install("probe", "1.0.0");
        admin.rescan();
        install("probe", "1.1.0");
        OverlayRescan result = admin.rescan();
        assertThat(result.rejected()).containsEntry("probe", "ALREADY_LOADED");
        assertThat(result.removed()).isEmpty();
        assertThat(runtime.manifest("probe")).get().extracting(m -> m.version()).isEqualTo("1.0.0");
    }

    @Test
    void anUpgradeNeedsAnUnloadFirst() throws IOException {
        install("probe", "1.0.0");
        admin.rescan();
        install("probe", "1.1.0");
        assertThat(admin.unload("probe")).isTrue();
        assertThat(admin.rescan().loaded()).containsExactly("probe");
        assertThat(runtime.manifest("probe")).get().extracting(m -> m.version()).isEqualTo("1.1.0");
    }

    @Test
    void aStoredHashRevocationRemovesTheOverlayAndBlocksItsReload() throws IOException {
        install("probe");
        admin.rescan();
        store.addHash(sha256(wasm));
        OverlayRescan result = admin.rescan();
        assertThat(result.removed()).containsExactly("probe");
        assertThat(result.rejected()).containsEntry("probe", "HASH_REVOKED");
        assertThat(runtime.installed()).isEmpty();
    }

    @Test
    void aStoredKeyRevocationBlocksTheSigner() throws IOException {
        install("probe");
        store.addKey("acme");
        OverlayRescan result = admin.rescan();
        assertThat(result.loaded()).isEmpty();
        assertThat(result.rejected()).containsEntry("probe", "KEY_REVOKED");
    }

    @Test
    void aConfiguredRevocationStillApplies() throws IOException {
        admin = new OverlayAdministrator(properties(true, List.of(sha256(wasm))), runtime, store);
        install("probe");
        assertThat(admin.rescan().rejected()).containsEntry("probe", "HASH_REVOKED");
    }

    @Test
    void unloadWhereMatchesSignerAndHash() throws IOException {
        install("probe");
        admin.rescan();
        assertThat(admin.unloadSignedBy("elsewhere")).isEmpty();
        assertThat(admin.unloadWithHash("0".repeat(64))).isEmpty();
        assertThat(admin.unloadWithHash(sha256(wasm))).containsExactly("probe");
        assertThat(admin.unload("probe")).isFalse();
        install("again");
        install("zebra");
        admin.rescan(); // « probe », retiré plus haut mais resté dans le répertoire, est rechargé
        assertThat(admin.unloadSignedBy("acme")).containsExactly("again", "probe", "zebra");
    }

    @Test
    void anUnreadableDirectoryNeverUnloadsAnything() throws IOException {
        install("probe");
        admin.rescan();
        OverlayProperties moved = new OverlayProperties(true, root.resolve("absent").toString(), properties(true, List.of()).trustedKeys(),
                List.of(), List.of(), 2, 1, 8_388_608, 1_024, 10_000, 16_777_216, 200, 67_108_864L, 65_536);
        OverlayAdministrator broken = new OverlayAdministrator(moved, runtime, store);
        assertThatThrownBy(broken::rescan).isInstanceOf(be.myrmacta.domain.overlay.port.in.ManageOverlaysUseCase.OverlayDirectoryUnavailableException.class);
        assertThat(runtime.installed()).hasSize(1);
    }

    @Test
    void aPackageThatFailsToReadDoesNotUnloadAHealthyOverlay() throws IOException {
        install("probe");
        admin.rescan();
        Files.delete(root.resolve("probe/overlay.sig"));
        OverlayRescan result = admin.rescan();
        assertThat(result.rejected()).containsEntry("probe", "FILE_MISSING");
        assertThat(result.removed()).isEmpty();
        assertThat(runtime.installed()).hasSize(1);
    }

    @Test
    void aForgedReplacementDoesUnloadTheOverlay() throws IOException {
        install("probe");
        admin.rescan();
        Files.write(root.resolve("probe/overlay.sig"), new byte[64]);
        OverlayRescan result = admin.rescan();
        assertThat(result.rejected()).containsEntry("probe", "SIGNATURE_INVALID");
        assertThat(result.removed()).containsExactly("probe");
    }

    @Test
    void aDisabledInstanceDoesNothing() throws IOException {
        install("probe");
        OverlayAdministrator off = new OverlayAdministrator(properties(false, List.of()), runtime, store);
        assertThat(off.enabled()).isFalse();
        assertThat(off.rescan().loaded()).isEmpty();
        assertThat(runtime.installed()).isEmpty();
    }

    @Test
    void exposesTrustedAndConfiguredRevocations() {
        assertThat(admin.trustedKeyIds()).containsExactly("acme");
        assertThat(admin.configuredRevokedKeys()).isEmpty();
        assertThat(admin.configuredRevokedHashes()).isEmpty();
        assertThat(admin.installed()).isEmpty();
    }
}
