package be.myrmacta.domain.overlay.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.model.OverlayRescan;
import be.myrmacta.domain.overlay.port.in.ManageOverlaysUseCase;
import be.myrmacta.domain.overlay.port.in.ManageOverlaysUseCase.OverlayNotFoundException;
import be.myrmacta.domain.overlay.port.in.ManageOverlaysUseCase.OverlaysDisabledException;
import be.myrmacta.domain.overlay.port.out.OverlayAdminPort;
import be.myrmacta.domain.overlay.port.out.OverlayRevocationStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** TODO §163 (D-OVERLAY-ADMIN) — administration des overlays : gardes, ordre persistance puis retrait, désactivation. */
class ManageOverlaysUseCaseImplTest {

    private static final String HASH = "a".repeat(64);

    private static final class FakeAdmin implements OverlayAdminPort {
        boolean enabled = true;
        final List<String> events = new ArrayList<>();
        final List<OverlayManifest> installed = new ArrayList<>();

        @Override public boolean enabled() { return enabled; }
        @Override public List<OverlayManifest> installed() { return List.copyOf(installed); }
        @Override public Set<String> trustedKeyIds() { return Set.of("acme", "other"); }
        @Override public Set<String> configuredRevokedKeys() { return Set.of("other"); }
        @Override public Set<String> configuredRevokedHashes() { return Set.of("b".repeat(64)); }
        @Override public OverlayRescan rescan() {
            events.add("rescan");
            return new OverlayRescan(List.of("a"), List.of(), List.of(), Map.of());
        }
        @Override public boolean unload(String id) { events.add("unload:" + id); return installed.removeIf(m -> m.id().equals(id)); }
        @Override public List<String> unloadSignedBy(String keyId) { events.add("unloadKey:" + keyId); return List.of("a"); }
        @Override public List<String> unloadWithHash(String sha256) { events.add("unloadHash"); return List.of("a"); }
    }

    private static final class FakeStore implements OverlayRevocationStore {
        final Set<String> keys = new TreeSet<>();
        final Set<String> hashes = new TreeSet<>();
        final List<String> events;

        FakeStore(List<String> events) { this.events = events; }

        @Override public Set<String> keys() { return keys; }
        @Override public Set<String> hashes() { return hashes; }
        @Override public void addKey(String keyId) { events.add("store:key"); keys.add(keyId); }
        @Override public void addHash(String sha256) { events.add("store:hash"); hashes.add(sha256); }
    }

    private final FakeAdmin admin = new FakeAdmin();
    private final FakeStore store = new FakeStore(admin.events);
    private final ManageOverlaysUseCase useCase = new ManageOverlaysUseCaseImpl(admin, store);

    private static OverlayManifest manifest(String id) {
        return new OverlayManifest(id, "1.0.0", 1, "acme", HASH, "", OverlayLimits.DEFAULTS);
    }

    @Test
    void overviewMergesConfiguredAndStoredRevocations() {
        admin.installed.add(manifest("zip-reader"));
        store.keys.add("acme");
        store.hashes.add(HASH);

        var overview = useCase.overview();

        assertThat(overview.enabled()).isTrue();
        assertThat(overview.installed()).extracting(OverlayManifest::id).containsExactly("zip-reader");
        assertThat(overview.revoked().keys()).containsExactly("acme", "other");
        assertThat(overview.revoked().hashes()).containsExactly(HASH, "b".repeat(64));
    }

    @Test
    void overviewOfADisabledInstanceIsEmptyAndReadsNothing() {
        admin.enabled = false;
        admin.installed.add(manifest("zip-reader"));
        var overview = useCase.overview();
        assertThat(overview.enabled()).isFalse();
        assertThat(overview.installed()).isEmpty();
        assertThat(overview.revoked().keys()).isEmpty();
    }

    @Test
    void everyWriteIsRefusedWhenDisabled() {
        admin.enabled = false;
        assertThatThrownBy(useCase::rescan).isInstanceOf(OverlaysDisabledException.class);
        assertThatThrownBy(() -> useCase.unload("zip-reader")).isInstanceOf(OverlaysDisabledException.class);
        assertThatThrownBy(() -> useCase.revokeHash(HASH)).isInstanceOf(OverlaysDisabledException.class);
        assertThatThrownBy(() -> useCase.revokeKey("acme")).isInstanceOf(OverlaysDisabledException.class);
        assertThat(admin.events).isEmpty();
        assertThat(store.hashes).isEmpty();
    }

    @Test
    void rescanDelegates() {
        assertThat(useCase.rescan().loaded()).containsExactly("a");
    }

    @Test
    void unloadRemovesALoadedOverlayAndRefusesAnUnknownOrMalformedId() {
        admin.installed.add(manifest("zip-reader"));
        useCase.unload("zip-reader");
        assertThat(admin.installed).isEmpty();
        assertThatThrownBy(() -> useCase.unload("zip-reader")).isInstanceOf(OverlayNotFoundException.class);
        assertThatThrownBy(() -> useCase.unload("../x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> useCase.unload(null)).isInstanceOf(IllegalArgumentException.class);
        // seuls les identifiants bien formés atteignent le port : deux essais valides, aucun pour « ../x » ni null
        assertThat(admin.events).containsExactly("unload:zip-reader", "unload:zip-reader");
    }

    @Test
    void revokingAHashPersistsBeforeUnloading() {
        assertThat(useCase.revokeHash(HASH)).containsExactly("a");
        assertThat(admin.events).containsExactly("store:hash", "unloadHash");
        assertThat(store.hashes).containsExactly(HASH);
    }

    @Test
    void revokingAHashRefusesAnythingButSha256InLowerCase() {
        for (String bad : new String[] {null, "", "A".repeat(64), "a".repeat(63), "a".repeat(65), "g".repeat(64), " " + "a".repeat(63)}) {
            assertThatThrownBy(() -> useCase.revokeHash(bad)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(store.hashes).isEmpty();
        assertThat(admin.events).isEmpty();
    }

    @Test
    void revokingAKeyPersistsBeforeUnloadingAndOnlyForATrustedKey() {
        assertThat(useCase.revokeKey("acme")).containsExactly("a");
        assertThat(admin.events).containsExactly("store:key", "unloadKey:acme");
        assertThatThrownBy(() -> useCase.revokeKey("typo")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> useCase.revokeKey(null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(store.keys).containsExactly("acme");
    }

    @Test
    void aFailingStoreLeavesTheOverlayLoaded() {
        OverlayRevocationStore failing = new OverlayRevocationStore() {
            @Override public Set<String> keys() { return Set.of(); }
            @Override public Set<String> hashes() { return Set.of(); }
            @Override public void addKey(String keyId) { throw new IllegalStateException("db down"); }
            @Override public void addHash(String sha256) { throw new IllegalStateException("db down"); }
        };
        ManageOverlaysUseCase uc = new ManageOverlaysUseCaseImpl(admin, failing);
        assertThatThrownBy(() -> uc.revokeHash(HASH)).isInstanceOf(IllegalStateException.class);
        assertThat(admin.events).isEmpty();
    }
}
