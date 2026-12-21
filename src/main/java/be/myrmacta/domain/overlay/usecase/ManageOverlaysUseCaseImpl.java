package be.myrmacta.domain.overlay.usecase;

import be.myrmacta.domain.overlay.model.OverlayRescan;
import be.myrmacta.domain.overlay.model.OverlayRevocations;
import be.myrmacta.domain.overlay.port.in.ManageOverlaysUseCase;
import be.myrmacta.domain.overlay.port.out.OverlayAdminPort;
import be.myrmacta.domain.overlay.port.out.OverlayRevocationStore;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * TODO §163 (D-OVERLAY-ADMIN) — administration des overlays. Les révocations sont persistées avant tout retrait de la
 * mémoire : si la persistance échoue, rien n'a changé ; si le retrait échoue, la révocation tient au prochain démarrage.
 * Les opérations d'écriture sont refusées quand les overlays sont désactivés.
 */
public final class ManageOverlaysUseCaseImpl implements ManageOverlaysUseCase {

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{1,63}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private final OverlayAdminPort admin;
    private final OverlayRevocationStore store;

    public ManageOverlaysUseCaseImpl(OverlayAdminPort admin, OverlayRevocationStore store) {
        this.admin = Objects.requireNonNull(admin, "admin");
        this.store = Objects.requireNonNull(store, "store");
    }

    @Override
    public Overview overview() {
        if (!admin.enabled()) {
            return new Overview(false, List.of(), new OverlayRevocations(Set.of(), Set.of()));
        }
        return new Overview(true, admin.installed(), revocations());
    }

    @Override
    public OverlayRescan rescan() {
        requireEnabled();
        return admin.rescan();
    }

    @Override
    public void unload(String overlayId) {
        requireEnabled();
        if (overlayId == null || !ID.matcher(overlayId).matches()) {
            throw new IllegalArgumentException("overlay id is malformed");
        }
        if (!admin.unload(overlayId)) {
            throw new OverlayNotFoundException();
        }
    }

    @Override
    public List<String> revokeHash(String sha256) {
        requireEnabled();
        if (sha256 == null || !SHA256.matcher(sha256).matches()) {
            throw new IllegalArgumentException("hash must be 64 lowercase hexadecimal characters");
        }
        store.addHash(sha256);
        return admin.unloadWithHash(sha256);
    }

    @Override
    public List<String> revokeKey(String keyId) {
        requireEnabled();
        if (keyId == null || !admin.trustedKeyIds().contains(keyId)) {
            throw new IllegalArgumentException("key must be one of the trusted keys of the instance");
        }
        store.addKey(keyId);
        return admin.unloadSignedBy(keyId);
    }

    private OverlayRevocations revocations() {
        Set<String> keys = new HashSet<>(admin.configuredRevokedKeys());
        keys.addAll(store.keys());
        Set<String> hashes = new HashSet<>(admin.configuredRevokedHashes());
        hashes.addAll(store.hashes());
        return new OverlayRevocations(keys, hashes);
    }

    private void requireEnabled() {
        if (!admin.enabled()) {
            throw new OverlaysDisabledException();
        }
    }
}
