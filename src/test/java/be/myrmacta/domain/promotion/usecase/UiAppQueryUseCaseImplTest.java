package be.myrmacta.domain.promotion.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.UiAppSnapshot;
import be.myrmacta.domain.promotion.model.UiAppViewer;
import be.myrmacta.domain.promotion.port.out.UiAppAccessRepository;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class UiAppQueryUseCaseImplTest {

    private static final UiAppViewer ADMIN = new UiAppViewer("admin", true);

    private final UiAppRepository repository = mock(UiAppRepository.class);
    private final UiAppAccessRepository access = mock(UiAppAccessRepository.class);
    private final UserGroupsUseCase groups = mock(UserGroupsUseCase.class);
    private final UiAppQueryUseCaseImpl useCase = new UiAppQueryUseCaseImpl("t1", repository, access, groups);

    @Test
    void anInterfaceExistsWhenTheRepositoryHoldsItForThisTenant() {
        when(repository.exists("t1", "demo")).thenReturn(true);
        when(repository.exists("t1", "other")).thenReturn(false);
        assertThat(useCase.exists("demo", ADMIN)).isTrue();
        assertThat(useCase.exists("other", ADMIN)).isFalse();
    }

    @Test
    void aMalformedIdNeverReachesTheRepository() {
        for (String bad : new String[] {null, "", "Demo", "../x", "a/b", "a b"}) {
            assertThat(useCase.exists(bad, ADMIN)).as(String.valueOf(bad)).isFalse();
        }
        verifyNoInteractions(repository);
    }

    private void installed(String id, String sha, Map<String, String> files) {
        when(repository.fingerprint("t1", id)).thenReturn(Optional.of(sha));
        when(repository.find("t1", id)).thenReturn(Optional.of(new UiAppSnapshot(id, files, sha, 1)));
    }

    @Test
    void aFileIsReturnedWithAnEtagThatChangesWithTheInterfaceAndThePath() {
        installed("demo", "s1", Map.of("app.yaml", "id: demo\n", "screens/a.yaml", "x: 1\n"));
        var file = useCase.file("demo", "screens/a.yaml", ADMIN).orElseThrow();
        assertThat(file.path()).isEqualTo("screens/a.yaml");
        assertThat(file.text()).isEqualTo("x: 1\n");
        assertThat(file.etag()).isEqualTo(BundleEntry.sha256("s1 screens/a.yaml".getBytes(StandardCharsets.UTF_8)));
        assertThat(useCase.file("demo", "app.yaml", ADMIN).orElseThrow().etag()).isNotEqualTo(file.etag());
        installed("demo", "s2", Map.of("app.yaml", "id: demo\n", "screens/a.yaml", "x: 1\n"));
        assertThat(useCase.file("demo", "screens/a.yaml", ADMIN).orElseThrow().etag()).isNotEqualTo(file.etag());
    }

    @Test
    void thePathsOfAnInterfaceAreSortedAndOnlyForAnAllowedViewerOfAKnownInterface() {
        installed("demo", "s1", Map.of("screens/b.yaml", "x: 1\n", "app.yaml", "id: demo\n", "screens/a.yaml", "x: 1\n"));
        assertThat(useCase.paths("demo", ADMIN)).contains(java.util.List.of("app.yaml", "screens/a.yaml", "screens/b.yaml"));
        assertThat(useCase.paths("Demo", ADMIN)).isEmpty();
        assertThat(useCase.paths("other", ADMIN)).isEmpty();
        when(repository.fingerprint("t1", "gone")).thenReturn(Optional.empty());
        assertThat(useCase.paths("gone", ADMIN)).isEmpty();
    }

    @Test
    void aPathIsNeverInterpretedAndOnlyAnExactFileMatches() {
        installed("demo", "s1", Map.of("app.yaml", "id: demo\n", "screens/a.yaml", "x: 1\n"));
        for (String bad : new String[] {null, "", "../app.yaml", "screens/../app.yaml", "/app.yaml", "screens//a.yaml", "screens/", ".hidden",
                "screens/a.yaml/", "SCREENS/a.yaml", "missing.yaml", "app.yaml\u0000", "a b.yaml", "screens\\a.yaml"}) {
            assertThat(useCase.file("demo", bad, ADMIN)).as(String.valueOf(bad)).isEmpty();
        }
        assertThat(useCase.file("Demo", "app.yaml", ADMIN)).isEmpty();
        assertThat(useCase.file("other", "app.yaml", ADMIN)).isEmpty();
    }

    @Test
    void theParsedInterfaceIsKeptWhileItsFingerprintIsUnchangedAndReloadedWhenItChanges() {
        installed("demo", "s1", Map.of("app.yaml", "v1\n"));
        assertThat(useCase.file("demo", "app.yaml", ADMIN).orElseThrow().text()).isEqualTo("v1\n");
        assertThat(useCase.file("demo", "app.yaml", ADMIN).orElseThrow().text()).isEqualTo("v1\n");
        verify(repository, times(1)).find("t1", "demo");
        installed("demo", "s2", Map.of("app.yaml", "v2\n"));
        assertThat(useCase.file("demo", "app.yaml", ADMIN).orElseThrow().text()).isEqualTo("v2\n");
        verify(repository, times(2)).find("t1", "demo");
    }

    @Test
    void anInterfaceRemovedMeanwhileIsNotServedFromTheCache() {
        installed("demo", "s1", Map.of("app.yaml", "v1\n"));
        assertThat(useCase.file("demo", "app.yaml", ADMIN)).isPresent();
        when(repository.fingerprint("t1", "demo")).thenReturn(Optional.empty());
        assertThat(useCase.file("demo", "app.yaml", ADMIN)).isEmpty();
        // la ligne disparaît entre l'empreinte et la lecture : rien n'est servi
        when(repository.fingerprint("t1", "demo")).thenReturn(Optional.of("s9"));
        when(repository.find("t1", "demo")).thenReturn(Optional.empty());
        assertThat(useCase.file("demo", "app.yaml", ADMIN)).isEmpty();
    }

    @Test
    void onlyAFewInterfacesStayInMemory() {
        for (int i = 0; i < UiAppQueryUseCaseImpl.CACHED_APPS + 1; i++) {
            installed("app" + i, "s", Map.of("app.yaml", "x\n"));
            useCase.file("app" + i, "app.yaml", ADMIN);
        }
        useCase.file("app0", "app.yaml", ADMIN); // la plus ancienne a été évincée : relue
        verify(repository, times(2)).find("t1", "app0");
        useCase.file("app" + UiAppQueryUseCaseImpl.CACHED_APPS, "app.yaml", ADMIN); // la plus récente est restée
        verify(repository, times(1)).find("t1", "app" + UiAppQueryUseCaseImpl.CACHED_APPS);
    }

    /** Des requêtes simultanées sur une interface absente du cache ne la chargent qu'une fois. */
    @Test
    void concurrentRequestsLoadTheInterfaceOnlyOnce() throws Exception {
        when(repository.fingerprint("t1", "demo")).thenReturn(Optional.of("s1"));
        java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        when(repository.find("t1", "demo")).thenAnswer(call -> {
            inside.countDown();
            release.await(10, java.util.concurrent.TimeUnit.SECONDS);
            return Optional.of(new UiAppSnapshot("demo", Map.of("app.yaml", "x\n"), "s1", 1));
        });
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            java.util.List<java.util.concurrent.Future<Boolean>> calls = new java.util.ArrayList<>();
            calls.add(pool.submit(() -> useCase.file("demo", "app.yaml", ADMIN).isPresent()));
            assertThat(inside.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 7; i++) {
                calls.add(pool.submit(() -> useCase.file("demo", "app.yaml", ADMIN).isPresent()));
            }
            Thread.sleep(200);
            release.countDown();
            for (var call : calls) {
                assertThat(call.get(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            pool.shutdownNow();
        }
        verify(repository, times(1)).find("t1", "demo");
    }

    /** Pas plus de deux interfaces ne se chargent en même temps, quelles qu'elles soient. */
    @Test
    void atMostTwoInterfacesLoadAtTheSameTime() throws Exception {
        java.util.concurrent.atomic.AtomicInteger running = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger peak = new java.util.concurrent.atomic.AtomicInteger();
        for (int i = 0; i < 6; i++) {
            String id = "app" + i;
            when(repository.fingerprint("t1", id)).thenReturn(Optional.of("s"));
            when(repository.find("t1", id)).thenAnswer(call -> {
                peak.accumulateAndGet(running.incrementAndGet(), Math::max);
                Thread.sleep(100);
                running.decrementAndGet();
                return Optional.of(new UiAppSnapshot(id, Map.of("app.yaml", "x\n"), "s", 1));
            });
        }
        var pool = java.util.concurrent.Executors.newFixedThreadPool(6);
        try {
            java.util.List<java.util.concurrent.Future<?>> calls = new java.util.ArrayList<>();
            for (int i = 0; i < 6; i++) {
                String id = "app" + i;
                calls.add(pool.submit(() -> useCase.file(id, "app.yaml", ADMIN)));
            }
            for (var call : calls) {
                call.get(20, java.util.concurrent.TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(peak.get()).isEqualTo(UiAppQueryUseCaseImpl.MAX_LOADS);
    }

    /** Au-delà de deux lectures en cours, un troisième appel est refusé après l'attente maximale au lieu de bloquer un thread sans fin. */
    @Test
    void aThirdConcurrentLoadIsRefusedInsteadOfBlockingForever() throws Exception {
        var release = new java.util.concurrent.CountDownLatch(1);
        var started = new java.util.concurrent.CountDownLatch(2);
        for (int i = 0; i < 3; i++) {
            String id = "app" + i;
            when(repository.fingerprint("t1", id)).thenReturn(Optional.of("s"));
            when(repository.find("t1", id)).thenAnswer(call -> {
                started.countDown();
                release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return Optional.of(new UiAppSnapshot(id, Map.of("app.yaml", "x\n"), "s", 1));
            });
        }
        var busyUseCase = new UiAppQueryUseCaseImpl("t1", repository, access, groups, UiAppQueryUseCaseImpl.MAX_CACHED_CHARS, 150);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> busyUseCase.file("app0", "app.yaml", ADMIN));
            var second = pool.submit(() -> busyUseCase.file("app1", "app.yaml", ADMIN));
            assertThat(started.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> busyUseCase.file("app2", "app.yaml", ADMIN))
                    .isInstanceOf(be.myrmacta.domain.promotion.model.UiAppBusyException.class);
            release.countDown();
            assertThat(first.get(5, java.util.concurrent.TimeUnit.SECONDS)).isPresent();
            assertThat(second.get(5, java.util.concurrent.TimeUnit.SECONDS)).isPresent();
            // une fois les lectures finies, la place est rendue
            assertThat(busyUseCase.file("app2", "app.yaml", ADMIN)).isPresent();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    /** Le cache est borné en volume : une interface chargée écarte les plus anciennes quand le budget est dépassé, jamais elle-même. */
    @Test
    void theCacheIsBoundedByVolumeAndKeepsTheLatestInterface() {
        for (String id : new String[] {"app0", "app1"}) {
            when(repository.fingerprint("t1", id)).thenReturn(Optional.of("s"));
            when(repository.find("t1", id)).thenReturn(Optional.of(new UiAppSnapshot(id, Map.of("app.yaml", "x".repeat(60)), "s", 1)));
        }
        var small = new UiAppQueryUseCaseImpl("t1", repository, access, groups, 100, 150);
        small.file("app0", "app.yaml", ADMIN);
        small.file("app1", "app.yaml", ADMIN);   // 120 > 100 : app0 est écartée, app1 reste
        small.file("app1", "app.yaml", ADMIN);
        small.file("app0", "app.yaml", ADMIN);   // rechargée
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(1)).find("t1", "app1");
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(2)).find("t1", "app0");
    }

    private void snapshotOf(String id, String fingerprint, int size) {
        when(repository.fingerprint("t1", id)).thenReturn(Optional.of(fingerprint));
        when(repository.find("t1", id)).thenReturn(Optional.of(new UiAppSnapshot(id, Map.of("app.yaml", "x".repeat(size)), fingerprint, 1)));
    }

    /** Le volume compté suit la réalité : un budget exactement atteint n'écarte rien, et une interface supprimée ou écartée rend sa part. */
    @Test
    void theVolumeBudgetIsExactAndGivenBackWhenAnInterfaceLeavesTheCache() {
        var cache = new UiAppQueryUseCaseImpl("t1", repository, access, groups, 100, 150);
        snapshotOf("a", "s", 50);
        snapshotOf("b", "s", 50);
        cache.file("a", "app.yaml", ADMIN);
        cache.file("b", "app.yaml", ADMIN);   // 100 = budget : rien n'est écarté
        cache.file("a", "app.yaml", ADMIN);
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(1)).find("t1", "a");

        // une interface supprimée rend sa part
        snapshotOf("c", "s", 60);
        cache.file("c", "app.yaml", ADMIN);   // 160 > 100 : a est écartée (50), reste b + c = 110 > 100 : b aussi
        when(repository.fingerprint("t1", "c")).thenReturn(Optional.empty());
        assertThat(cache.file("c", "app.yaml", ADMIN)).isEmpty();
        snapshotOf("d", "s", 40);
        snapshotOf("e", "s", 40);
        cache.file("d", "app.yaml", ADMIN);
        cache.file("e", "app.yaml", ADMIN);   // 80 : si la part de c n'avait pas été rendue, d serait écartée
        cache.file("d", "app.yaml", ADMIN);
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(1)).find("t1", "d");
    }

    /** Une interface rechargée (empreinte changée) remplace sa version dans le volume au lieu de s'y ajouter. */
    @Test
    void aReloadedInterfaceReplacesItsOwnVolume() {
        var cache = new UiAppQueryUseCaseImpl("t1", repository, access, groups, 100, 150);
        snapshotOf("a", "s1", 60);
        cache.file("a", "app.yaml", ADMIN);
        snapshotOf("a", "s2", 60);
        cache.file("a", "app.yaml", ADMIN);   // rechargée : 60, pas 120
        snapshotOf("b", "s", 30);
        cache.file("b", "app.yaml", ADMIN);   // 90 <= 100
        cache.file("a", "app.yaml", ADMIN);   // toujours en cache : deux lectures en tout (s1, s2)
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(2)).find("t1", "a");
    }

    /** Un thread interrompu n'attend pas : refus, et l'interruption reste visible de l'appelant. */
    @Test
    void anInterruptedCallerIsRefusedAndStaysInterrupted() {
        snapshotOf("a", "s", 10);
        Thread.currentThread().interrupt();
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> useCase.file("a", "app.yaml", ADMIN))
                    .isInstanceOf(be.myrmacta.domain.promotion.model.UiAppBusyException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    // --- accès par groupes (A3b.1) ---

    private void withGroups(String appId, Set<String> authorized, String userId, Set<String> userGroups) {
        when(access.groups("t1", appId)).thenReturn(authorized);
        when(groups.groupsOf(userId)).thenReturn(userGroups);
        installed(appId, "s", Map.of("app.yaml", "x\n"));
        when(repository.exists("t1", appId)).thenReturn(true);
    }

    @Test
    void aMemberOfAnAuthorizedGroupOpensTheInterfaceAndItsFiles() {
        withGroups("demo", Set.of("RH", "IT"), "u1", Set.of("IT", "OTHER"));
        var member = new UiAppViewer("u1", false);
        assertThat(useCase.exists("demo", member)).isTrue();
        assertThat(useCase.file("demo", "app.yaml", member)).isPresent();
    }

    @Test
    void aNonMemberAnAnonymousAndAnInterfaceWithoutGroupsAreRefusedBeforeAnyRead() {
        withGroups("demo", Set.of("RH"), "u2", Set.of("IT"));
        var outsider = new UiAppViewer("u2", false);
        assertThat(useCase.exists("demo", outsider)).isFalse();
        assertThat(useCase.file("demo", "app.yaml", outsider)).isEmpty();
        assertThat(useCase.exists("demo", null)).isFalse();
        assertThat(useCase.file("demo", "app.yaml", null)).isEmpty();
        assertThat(useCase.exists("demo", new UiAppViewer(null, false))).isFalse();
        // aucune lecture de l'interface (ni empreinte, ni existence, ni fichiers) pour un refusé
        verify(repository, org.mockito.Mockito.never()).exists("t1", "demo");
        verify(repository, org.mockito.Mockito.never()).fingerprint("t1", "demo");
        verify(repository, org.mockito.Mockito.never()).find("t1", "demo");

        withGroups("closed", Set.of(), "u1", Set.of("RH", "IT"));
        assertThat(useCase.exists("closed", new UiAppViewer("u1", false))).isFalse();
        assertThat(useCase.file("closed", "app.yaml", new UiAppViewer("u1", false))).isEmpty();
        // un administrateur voit une interface sans groupe
        assertThat(useCase.exists("closed", ADMIN)).isTrue();
    }

    @Test
    void anAuthorizedGroupDoesNotOpenAnInterfaceThatDoesNotExist() {
        when(access.groups("t1", "ghost")).thenReturn(Set.of("RH"));
        when(groups.groupsOf("u1")).thenReturn(Set.of("RH"));
        when(repository.exists("t1", "ghost")).thenReturn(false);
        when(repository.fingerprint("t1", "ghost")).thenReturn(Optional.empty());
        assertThat(useCase.exists("ghost", new UiAppViewer("u1", false))).isFalse();
        assertThat(useCase.file("ghost", "app.yaml", new UiAppViewer("u1", false))).isEmpty();
    }

    @Test
    void membershipIsComputedForEveryNonAdminCallWhateverTheInterface() {
        when(groups.groupsOf("u1")).thenReturn(Set.of("RH"));
        when(access.groups("t1", "ghost")).thenReturn(Set.of());
        var viewer = new UiAppViewer("u1", false);
        assertThat(useCase.exists("ghost", viewer)).isFalse();
        verify(groups).groupsOf("u1");   // même coût qu'une interface qui existe : pas de différence de temps exploitable
    }

    @Test
    void membershipIsKeptForTenSecondsThenRecomputed() {
        long[] now = {0};
        var timed = new UiAppQueryUseCaseImpl("t1", repository, access, groups, UiAppQueryUseCaseImpl.MAX_CACHED_CHARS, 150, () -> now[0]);
        when(access.groups("t1", "demo")).thenReturn(Set.of("RH"));
        when(repository.exists("t1", "demo")).thenReturn(true);
        when(groups.groupsOf("u1")).thenReturn(Set.of("RH"));
        var viewer = new UiAppViewer("u1", false);
        assertThat(timed.exists("demo", viewer)).isTrue();
        when(groups.groupsOf("u1")).thenReturn(Set.of());
        now[0] = UiAppQueryUseCaseImpl.MEMBERSHIP_TTL_NANOS - 1;
        assertThat(timed.exists("demo", viewer)).isTrue();          // encore l'ancienne appartenance
        verify(groups, times(1)).groupsOf("u1");
        now[0] = UiAppQueryUseCaseImpl.MEMBERSHIP_TTL_NANOS;
        assertThat(timed.exists("demo", viewer)).isFalse();         // recalculée : le groupe est perdu
        verify(groups, times(2)).groupsOf("u1");
    }

    @Test
    void theMembershipTableIsBounded() {
        long[] now = {0};
        var timed = new UiAppQueryUseCaseImpl("t1", repository, access, groups, UiAppQueryUseCaseImpl.MAX_CACHED_CHARS, 150, () -> now[0]);
        when(access.groups("t1", "demo")).thenReturn(Set.of("RH"));
        for (int i = 0; i < UiAppQueryUseCaseImpl.MAX_MEMBERSHIPS + 1; i++) {
            when(groups.groupsOf("u" + i)).thenReturn(Set.of());
            timed.exists("demo", new UiAppViewer("u" + i, false));
        }
        // la table a été vidée à la 1001e : u0 est recalculé
        timed.exists("demo", new UiAppViewer("u0", false));
        verify(groups, times(2)).groupsOf("u0");
    }
}
