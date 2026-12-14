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

    /** Lectures complètes d'une interface simultanées au plus (chacune charge jusqu'à une quinzaine de Mio). */
    static final int MAX_LOADS = 2;

    private final String tenantId;
    private final java.util.concurrent.ConcurrentHashMap<String, Object> loadLocks = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.Semaphore loads = new java.util.concurrent.Semaphore(MAX_LOADS);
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
                : Optional.of(new UiAppFile(path, text, BundleEntry.sha256((snapshot.sha256() + " " + path).getBytes(StandardCharsets.UTF_8))));
    }

    /**
     * L'interface en cache si son empreinte est celle en place ; sinon relue, une seule fois à la fois par interface (les requêtes
     * concurrentes attendent la même lecture) et au plus {@link #MAX_LOADS} lectures en même temps pour toute l'instance. Le cache est celui
     * d'un seul tenant : le cas d'usage est lié à {@code tenantId}.
     */
    private UiAppSnapshot snapshot(String appId, String fingerprint) {
        UiAppSnapshot cached = cached(appId, fingerprint);
        if (cached != null) {
            return cached;
        }
        Object lock = loadLocks.computeIfAbsent(appId, k -> new Object());
        synchronized (lock) {
            cached = cached(appId, fingerprint);
            if (cached != null) {
                return cached;
            }
            loads.acquireUninterruptibly();
            try {
                UiAppSnapshot fresh = repository.find(tenantId, appId).orElse(null);
                synchronized (cache) {
                    if (fresh == null) {
                        cache.remove(appId);
                    } else {
                        cache.put(appId, fresh);
                    }
                }
                return fresh;
            } finally {
                loads.release();
            }
        }
    }

    private UiAppSnapshot cached(String appId, String fingerprint) {
        synchronized (cache) {
            UiAppSnapshot cached = cache.get(appId);
            return cached != null && cached.sha256().equals(fingerprint) ? cached : null;
        }
    }
}
