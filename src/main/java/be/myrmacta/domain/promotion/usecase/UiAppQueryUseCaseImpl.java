package be.myrmacta.domain.promotion.usecase;

import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.UiAppBusyException;
import be.myrmacta.domain.promotion.model.UiAppFile;
import be.myrmacta.domain.promotion.model.UiAppFiles;
import be.myrmacta.domain.promotion.model.UiAppSnapshot;
import be.myrmacta.domain.promotion.model.UiAppViewer;
import be.myrmacta.domain.promotion.port.out.UiAppAccessRepository;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import java.util.Set;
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

    /** Texte total gardé en mémoire (en caractères, jusqu'à 2 octets chacun sur le tas) : borne le cache en volume, en plus de {@link #CACHED_APPS}. */
    static final long MAX_CACHED_CHARS = 32L * 1024 * 1024;

    /** Attente maximale d'une lecture déjà en cours ou d'une place de lecture : au-delà, l'appel est refusé (occupé) plutôt que de bloquer un thread. */
    static final long WAIT_MILLIS = 2_000;

    private final String tenantId;
    private final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.locks.ReentrantLock> loadLocks =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.Semaphore loads = new java.util.concurrent.Semaphore(MAX_LOADS);
    private final UiAppRepository repository;
    private final UiAppAccessRepository access;
    private final UserGroupsUseCase groups;
    private final Map<String, UiAppSnapshot> cache = new LinkedHashMap<>(8, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, UiAppSnapshot> eldest) {
            return size() > CACHED_APPS;
        }
    };
    private long cachedChars;

    private final long maxCachedChars;
    private final long waitMillis;

    public UiAppQueryUseCaseImpl(String tenantId, UiAppRepository repository, UiAppAccessRepository access, UserGroupsUseCase groups) {
        this(tenantId, repository, access, groups, MAX_CACHED_CHARS, WAIT_MILLIS);
    }

    UiAppQueryUseCaseImpl(String tenantId, UiAppRepository repository, UiAppAccessRepository access, UserGroupsUseCase groups, long maxCachedChars,
            long waitMillis) {
        this.access = Objects.requireNonNull(access, "access");
        this.groups = Objects.requireNonNull(groups, "groups");
        this.maxCachedChars = maxCachedChars;
        this.waitMillis = waitMillis;
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    @Override
    public boolean exists(String appId, UiAppViewer viewer) {
        return UiAppFiles.isValidId(appId) && allowed(appId, viewer) && repository.exists(tenantId, appId);
    }

    @Override
    public Optional<UiAppFile> file(String appId, String path, UiAppViewer viewer) {
        if (!UiAppFiles.isValidId(appId) || path == null || !allowed(appId, viewer)) {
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
                remove(appId);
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

    /** Administrateur du tenant, ou membre d'un groupe autorisé pour cette interface (aucun groupe autorisé : refusé). */
    private boolean allowed(String appId, UiAppViewer viewer) {
        if (viewer == null) {
            return false;
        }
        if (viewer.admin()) {
            return true;
        }
        Set<String> authorized = access.groups(tenantId, appId);
        if (authorized.isEmpty() || viewer.userId() == null) {
            return false;
        }
        for (String group : groups.groupsOf(viewer.userId())) {
            if (authorized.contains(group)) {
                return true;
            }
        }
        return false;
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
        java.util.concurrent.locks.ReentrantLock lock = loadLocks.computeIfAbsent(appId, k -> new java.util.concurrent.locks.ReentrantLock());
        boolean locked = false;
        boolean permit = false;
        try {
            locked = lock.tryLock(waitMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!locked) {
                throw new UiAppBusyException();
            }
            cached = cached(appId, fingerprint);
            if (cached != null) {
                return cached;
            }
            permit = loads.tryAcquire(waitMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!permit) {
                throw new UiAppBusyException();
            }
            UiAppSnapshot fresh = repository.find(tenantId, appId).orElse(null);
            synchronized (cache) {
                remove(appId);
                if (fresh != null) {
                    cache.put(appId, fresh);
                    cachedChars += chars(fresh);
                    evictOverBudget(appId);
                }
            }
            return fresh;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UiAppBusyException();
        } finally {
            if (permit) {
                loads.release();
            }
            if (locked) {
                lock.unlock();
            }
        }
    }

    /** À appeler sous {@code synchronized (cache)}. */
    private void remove(String appId) {
        UiAppSnapshot old = cache.remove(appId);
        if (old != null) {
            cachedChars -= chars(old);
        }
    }

    /** Écarte les interfaces les moins récentes tant que le volume dépasse le budget (la dernière chargée reste). À appeler sous le verrou du cache. */
    private void evictOverBudget(String keep) {
        java.util.Iterator<Map.Entry<String, UiAppSnapshot>> it = cache.entrySet().iterator();
        while (cachedChars > maxCachedChars && it.hasNext()) {
            Map.Entry<String, UiAppSnapshot> eldest = it.next();
            if (!eldest.getKey().equals(keep)) {
                cachedChars -= chars(eldest.getValue());
                it.remove();
            }
        }
    }

    private static long chars(UiAppSnapshot snapshot) {
        long total = 0;
        for (String text : snapshot.files().values()) {
            total += text.length();
        }
        return total;
    }

    private UiAppSnapshot cached(String appId, String fingerprint) {
        synchronized (cache) {
            UiAppSnapshot cached = cache.get(appId);
            return cached != null && cached.sha256().equals(fingerprint) ? cached : null;
        }
    }
}
