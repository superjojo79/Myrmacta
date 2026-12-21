package be.myrmacta.infrastructure.overlay;

import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.model.OverlayRescan;
import be.myrmacta.domain.overlay.port.in.ManageOverlaysUseCase;
import be.myrmacta.domain.overlay.port.out.OverlayAdminPort;
import be.myrmacta.domain.overlay.port.out.OverlayRevocationStore;
import be.myrmacta.infrastructure.config.OverlayProperties;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * TODO §163 (D-OVERLAY-ADMIN) — installation à chaud : relit le répertoire configuré avec les clés de la configuration et les
 * révocations de la configuration <em>et</em> de la base, charge ce qui est nouveau et valide, retire ce qui a disparu ou ne
 * passe plus la vérification. Aucun octet de paquet ne vient d'une requête. Les opérations sont sérialisées : un seul
 * rescan à la fois, et jamais en même temps qu'un retrait ou une révocation.
 */
public final class OverlayAdministrator implements OverlayAdminPort {

    private static final Set<String> KEEP_LOADED_ON =
            Set.of("ALREADY_LOADED", "LOAD_FAILED", "FILE_MISSING", "FILE_UNREADABLE");

    private final OverlayProperties properties;
    private final ChicoryOverlayRuntime runtime;
    private final OverlayRevocationStore store;

    public OverlayAdministrator(OverlayProperties properties, ChicoryOverlayRuntime runtime, OverlayRevocationStore store) {
        this.properties = properties;
        this.runtime = runtime;
        this.store = store;
    }

    @Override
    public boolean enabled() {
        return properties.enabled();
    }

    @Override
    public List<OverlayManifest> installed() {
        return runtime.installed();
    }

    @Override
    public Set<String> trustedKeyIds() {
        return properties.publicKeys().keySet();
    }

    @Override
    public Set<String> configuredRevokedKeys() {
        return properties.revokedKeySet();
    }

    @Override
    public Set<String> configuredRevokedHashes() {
        return properties.revokedHashSet();
    }

    @Override
    public synchronized OverlayRescan rescan() {
        if (!properties.enabled()) {
            return new OverlayRescan(List.of(), List.of(), List.of(), java.util.Map.of());
        }
        Set<String> revokedKeys = new HashSet<>(properties.revokedKeySet());
        revokedKeys.addAll(store.keys());
        Set<String> revokedHashes = new HashSet<>(properties.revokedHashSet());
        revokedHashes.addAll(store.hashes());
        OverlayPackageVerifier verifier = new OverlayPackageVerifier(
                properties.publicKeys(), revokedKeys, revokedHashes, properties.ceiling(), properties.maxModuleBytes());
        OverlayDirectoryLoader loader = new OverlayDirectoryLoader(
                verifier, runtime::load, properties.maxModuleBytes(),
                v -> runtime.manifest(v.manifest().id()).filter(v.manifest()::equals).isPresent());
        OverlayDirectoryLoader.Report report = loader.loadAll(Path.of(properties.directory()));
        if (!report.complete()) {
            // Un répertoire illisible ne prouve pas que les paquets ont disparu : on ne retire rien.
            throw new ManageOverlaysUseCase.OverlayDirectoryUnavailableException();
        }
        // Présent = chargé, inchangé, ou refusé pour une raison qui ne dit rien de la confiance : un autre overlay de même
        // identifiant est déjà chargé (jamais de remplacement en place), ou un échec passager (copie en cours, erreur
        // d'E/S, compilation). Un overlay sain n'est pas retiré parce qu'un déploiement a lu un paquet à moitié copié ;
        // un refus de vérification (signature, révocation, empreinte…) le retire.
        Set<String> present = new HashSet<>(report.loaded());
        present.addAll(report.unchanged());
        report.rejected().forEach((name, code) -> {
            if (KEEP_LOADED_ON.contains(code)) {
                present.add(name);
            }
        });
        List<String> removed = new ArrayList<>();
        for (OverlayManifest m : runtime.installed()) {
            if (!present.contains(m.id()) && runtime.unload(m.id())) {
                removed.add(m.id());
            }
        }
        return new OverlayRescan(report.loaded(), report.unchanged(), removed, report.rejected());
    }

    @Override
    public synchronized boolean unload(String overlayId) {
        return runtime.unload(overlayId);
    }

    @Override
    public synchronized List<String> unloadSignedBy(String keyId) {
        return runtime.unloadWhere(m -> m.signer().equals(keyId));
    }

    @Override
    public synchronized List<String> unloadWithHash(String sha256) {
        return runtime.unloadWhere(m -> m.wasmSha256().equals(sha256));
    }
}
