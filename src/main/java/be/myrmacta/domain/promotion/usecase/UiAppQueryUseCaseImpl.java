package be.myrmacta.domain.promotion.usecase;

import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.UiAppFile;
import be.myrmacta.domain.promotion.model.UiAppFiles;
import be.myrmacta.domain.promotion.model.UiAppSnapshot;
import be.myrmacta.domain.promotion.port.in.UiAppQueryUseCase;
import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public final class UiAppQueryUseCaseImpl implements UiAppQueryUseCase {

    /** Interfaces gardées en mémoire (jusqu'à 8 Mio de texte chacune) : borne la mémoire, jamais la justesse (l'empreinte est relue à chaque appel). */
    static final int CACHED_APPS = 4;

    private final String tenantId;
    private final UiAppRepository repository;
    private final Map<String, UiAppSnapshot> cache = new LinkedHashMap<>(8, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, UiAppSnapshot> eldest) {
            return size() > CACHED_APPS;
        }
    };

    public UiAppQueryUseCaseImpl(String tenantId, UiAppRepository repository) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    @Override
    public boolean exists(String appId) {
        return UiAppFiles.isValidId(appId) && repository.exists(tenantId, appId);
    }

    @Override
    public Optional<UiAppFile> file(String appId, String path) {
        if (!UiAppFiles.isValidId(appId) || path == null) {
            return Optional.empty();
        }
        try {
            UiAppFiles.requireSafePath(path);
        } catch (InvalidBundleException e) {
            return Optional.empty();
        }
        Optional<String> fingerprint = repository.fingerprint(tenantId, appId);
        if (fingerprint.isEmpty()) {
            synchronized (cache) {
                cache.remove(appId);
            }
            return Optional.empty();
        }
        UiAppSnapshot snapshot = snapshot(appId, fingerprint.get());
        if (snapshot == null) {
            return Optional.empty();
        }
        String text = snapshot.files().get(path);
        return text == null ? Optional.empty()
                : Optional.of(new UiAppFile(path, text, BundleEntry.sha256(text.getBytes(StandardCharsets.UTF_8))));
    }

    /** L'interface en cache si son empreinte est celle en place ; sinon relue (et remplacée). */
    private UiAppSnapshot snapshot(String appId, String fingerprint) {
        synchronized (cache) {
            UiAppSnapshot cached = cache.get(appId);
            if (cached != null && cached.sha256().equals(fingerprint)) {
                return cached;
            }
        }
        UiAppSnapshot fresh = repository.find(tenantId, appId).orElse(null);
        synchronized (cache) {
            if (fresh == null) {
                cache.remove(appId);
            } else {
                cache.put(appId, fresh);
            }
        }
        return fresh;
    }
}
