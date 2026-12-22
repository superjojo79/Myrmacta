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

    /** Durée de validité de l'appartenance aux groupes d'un utilisateur, en nanosecondes (10 s). */
    static final long MEMBERSHIP_TTL_NANOS = 10_000_000_000L;

    /** Utilisateurs dont l'appartenance est gardée : au-delà, la table est vidée. */
    static final int MAX_MEMBERSHIPS = 1000;

    private final java.util.concurrent.ConcurrentHashMap<String, MemberOf> memberships = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.function.LongSupplier ticker;
    private final long maxCachedChars;
    private final long waitMillis;

    public UiAppQueryUseCaseImpl(String tenantId, UiAppRepository repository, UiAppAccessRepository access, UserGroupsUseCase groups) {
        this(tenantId, repository, access, groups, MAX_CACHED_CHARS, WAIT_MILLIS, System::nanoTime);
    }

    UiAppQueryUseCaseImpl(String tenantId, UiAppRepository repository, UiAppAccessRepository access, UserGroupsUseCase groups, long maxCachedChars,
            long waitMillis) {
        this(tenantId, repository, access, groups, maxCachedChars, waitMillis, System::nanoTime);
    }

    UiAppQueryUseCaseImpl(String tenantId, UiAppRepository repository, UiAppAccessRepository access, UserGroupsUseCase groups, long maxCachedChars,
            long waitMillis, java.util.function.LongSupplier ticker) {
        this.ticker = Objects.requireNonNull(ticker, "ticker");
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
        UiAppSnapshot snapshot = current(appId);
        if (snapshot == null) {
            return Optional.empty();
        }
        String text = snapshot.files().get(path);
        return text == null ? Optional.empty()
                : Optional.of(new UiAppFile(path, text, BundleEntry.sha256((snapshot.sha256() + " " + path).getBytes(StandardCharsets.UTF_8))));
    }

    @Override
    public Optional<java.util.List<String>> paths(String appId, UiAppViewer viewer) {
        if (!UiAppFiles.isValidId(appId) || !allowed(appId, viewer)) {
            return Optional.empty();
        }
        UiAppSnapshot snapshot = current(appId);
        return snapshot == null ? Optional.empty() : Optional.of(snapshot.files().keySet().stream().sorted().toList());
    }

    /** L'interface en place, ou {@code null} : absente (le cache l'oublie) ou illisible. */
    private UiAppSnapshot current(String appId) {
        Optional<String> fingerprint = repository.fingerprint(tenantId, appId);
        if (fingerprint.isEmpty()) {
            synchronized (cache) {
                remove(appId);
            }
            return null;
        }
        return snapshot(appId, fingerprint.get());
    }

    /**
     * Groupes de l'utilisateur, gardés {@link #MEMBERSHIP_TTL_NANOS} : une page charge plusieurs fichiers, et le calcul (tous les groupes
     * du tenant) ne doit pas être refait à chaque requête. Un retrait de groupe est donc pris en compte au plus tard après ce délai.
     */
    private Set<String> groupsOf(String userId) {
        long now = ticker.getAsLong();
        MemberOf known = memberships.get(userId);
        if (known != null && now - known.at() < MEMBERSHIP_TTL_NANOS) {
            return known.groups();
        }
        Set<String> fresh = Set.copyOf(groups.groupsOf(userId));
        if (memberships.size() >= MAX_MEMBERSHIPS) {
            memberships.clear();
        }
        memberships.put(userId, new MemberOf(fresh, now));
        return fresh;
    }

    private record MemberOf(Set<String> groups, long at) {}

    /** Administrateur du tenant, ou membre d'un groupe autorisé pour cette interface (aucun groupe autorisé : refusé). */
    private boolean allowed(String appId, UiAppViewer viewer) {
        if (viewer == null) {
            return false;
        }
        if (viewer.admin()) {
            return true;
        }
        if (viewer.userId() == null) {
            return false;
        }
        // l'appartenance est toujours calculée, avant de savoir si l'interface existe ou a des groupes : même coût pour « refusé »
        // et « inconnu » (aucune différence de temps exploitable)
        Set<String> memberOf = groupsOf(viewer.userId());
        Set<String> authorized = access.groups(tenantId, appId);
        if (authorized.isEmpty()) {
            return false;
        }
        for (String group : memberOf) {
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
