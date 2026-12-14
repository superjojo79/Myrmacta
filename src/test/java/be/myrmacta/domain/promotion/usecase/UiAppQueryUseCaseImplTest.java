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
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class UiAppQueryUseCaseImplTest {

    private final UiAppRepository repository = mock(UiAppRepository.class);
    private final UiAppQueryUseCaseImpl useCase = new UiAppQueryUseCaseImpl("t1", repository);

    @Test
    void anInterfaceExistsWhenTheRepositoryHoldsItForThisTenant() {
        when(repository.exists("t1", "demo")).thenReturn(true);
        when(repository.exists("t1", "other")).thenReturn(false);
        assertThat(useCase.exists("demo")).isTrue();
        assertThat(useCase.exists("other")).isFalse();
    }

    @Test
    void aMalformedIdNeverReachesTheRepository() {
        for (String bad : new String[] {null, "", "Demo", "../x", "a/b", "a b"}) {
            assertThat(useCase.exists(bad)).as(String.valueOf(bad)).isFalse();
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
        var file = useCase.file("demo", "screens/a.yaml").orElseThrow();
        assertThat(file.path()).isEqualTo("screens/a.yaml");
        assertThat(file.text()).isEqualTo("x: 1\n");
        assertThat(file.etag()).isEqualTo(BundleEntry.sha256("s1 screens/a.yaml".getBytes(StandardCharsets.UTF_8)));
        assertThat(useCase.file("demo", "app.yaml").orElseThrow().etag()).isNotEqualTo(file.etag());
        installed("demo", "s2", Map.of("app.yaml", "id: demo\n", "screens/a.yaml", "x: 1\n"));
        assertThat(useCase.file("demo", "screens/a.yaml").orElseThrow().etag()).isNotEqualTo(file.etag());
    }

    @Test
    void aPathIsNeverInterpretedAndOnlyAnExactFileMatches() {
        installed("demo", "s1", Map.of("app.yaml", "id: demo\n", "screens/a.yaml", "x: 1\n"));
        for (String bad : new String[] {null, "", "../app.yaml", "screens/../app.yaml", "/app.yaml", "screens//a.yaml", "screens/", ".hidden",
                "screens/a.yaml/", "SCREENS/a.yaml", "missing.yaml", "app.yaml\u0000", "a b.yaml", "screens\\a.yaml"}) {
            assertThat(useCase.file("demo", bad)).as(String.valueOf(bad)).isEmpty();
        }
        assertThat(useCase.file("Demo", "app.yaml")).isEmpty();
        assertThat(useCase.file("other", "app.yaml")).isEmpty();
    }

    @Test
    void theParsedInterfaceIsKeptWhileItsFingerprintIsUnchangedAndReloadedWhenItChanges() {
        installed("demo", "s1", Map.of("app.yaml", "v1\n"));
        assertThat(useCase.file("demo", "app.yaml").orElseThrow().text()).isEqualTo("v1\n");
        assertThat(useCase.file("demo", "app.yaml").orElseThrow().text()).isEqualTo("v1\n");
        verify(repository, times(1)).find("t1", "demo");
        installed("demo", "s2", Map.of("app.yaml", "v2\n"));
        assertThat(useCase.file("demo", "app.yaml").orElseThrow().text()).isEqualTo("v2\n");
        verify(repository, times(2)).find("t1", "demo");
    }

    @Test
    void anInterfaceRemovedMeanwhileIsNotServedFromTheCache() {
        installed("demo", "s1", Map.of("app.yaml", "v1\n"));
        assertThat(useCase.file("demo", "app.yaml")).isPresent();
        when(repository.fingerprint("t1", "demo")).thenReturn(Optional.empty());
        assertThat(useCase.file("demo", "app.yaml")).isEmpty();
        // la ligne disparaît entre l'empreinte et la lecture : rien n'est servi
        when(repository.fingerprint("t1", "demo")).thenReturn(Optional.of("s9"));
        when(repository.find("t1", "demo")).thenReturn(Optional.empty());
        assertThat(useCase.file("demo", "app.yaml")).isEmpty();
    }

    @Test
    void onlyAFewInterfacesStayInMemory() {
        for (int i = 0; i < UiAppQueryUseCaseImpl.CACHED_APPS + 1; i++) {
            installed("app" + i, "s", Map.of("app.yaml", "x\n"));
            useCase.file("app" + i, "app.yaml");
        }
        useCase.file("app0", "app.yaml"); // la plus ancienne a été évincée : relue
        verify(repository, times(2)).find("t1", "app0");
        useCase.file("app" + UiAppQueryUseCaseImpl.CACHED_APPS, "app.yaml"); // la plus récente est restée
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
            calls.add(pool.submit(() -> useCase.file("demo", "app.yaml").isPresent()));
            assertThat(inside.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 7; i++) {
                calls.add(pool.submit(() -> useCase.file("demo", "app.yaml").isPresent()));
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
                calls.add(pool.submit(() -> useCase.file(id, "app.yaml")));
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
        var busyUseCase = new UiAppQueryUseCaseImpl("t1", repository, UiAppQueryUseCaseImpl.MAX_CACHED_CHARS, 150);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> busyUseCase.file("app0", "app.yaml"));
            var second = pool.submit(() -> busyUseCase.file("app1", "app.yaml"));
            assertThat(started.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> busyUseCase.file("app2", "app.yaml"))
                    .isInstanceOf(be.myrmacta.domain.promotion.model.UiAppBusyException.class);
            release.countDown();
            assertThat(first.get(5, java.util.concurrent.TimeUnit.SECONDS)).isPresent();
            assertThat(second.get(5, java.util.concurrent.TimeUnit.SECONDS)).isPresent();
            // une fois les lectures finies, la place est rendue
            assertThat(busyUseCase.file("app2", "app.yaml")).isPresent();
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
        var small = new UiAppQueryUseCaseImpl("t1", repository, 100, 150);
        small.file("app0", "app.yaml");
        small.file("app1", "app.yaml");   // 120 > 100 : app0 est écartée, app1 reste
        small.file("app1", "app.yaml");
        small.file("app0", "app.yaml");   // rechargée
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
        var cache = new UiAppQueryUseCaseImpl("t1", repository, 100, 150);
        snapshotOf("a", "s", 50);
        snapshotOf("b", "s", 50);
        cache.file("a", "app.yaml");
        cache.file("b", "app.yaml");   // 100 = budget : rien n'est écarté
        cache.file("a", "app.yaml");
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(1)).find("t1", "a");

        // une interface supprimée rend sa part
        snapshotOf("c", "s", 60);
        cache.file("c", "app.yaml");   // 160 > 100 : a est écartée (50), reste b + c = 110 > 100 : b aussi
        when(repository.fingerprint("t1", "c")).thenReturn(Optional.empty());
        assertThat(cache.file("c", "app.yaml")).isEmpty();
        snapshotOf("d", "s", 40);
        snapshotOf("e", "s", 40);
        cache.file("d", "app.yaml");
        cache.file("e", "app.yaml");   // 80 : si la part de c n'avait pas été rendue, d serait écartée
        cache.file("d", "app.yaml");
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(1)).find("t1", "d");
    }

    /** Une interface rechargée (empreinte changée) remplace sa version dans le volume au lieu de s'y ajouter. */
    @Test
    void aReloadedInterfaceReplacesItsOwnVolume() {
        var cache = new UiAppQueryUseCaseImpl("t1", repository, 100, 150);
        snapshotOf("a", "s1", 60);
        cache.file("a", "app.yaml");
        snapshotOf("a", "s2", 60);
        cache.file("a", "app.yaml");   // rechargée : 60, pas 120
        snapshotOf("b", "s", 30);
        cache.file("b", "app.yaml");   // 90 <= 100
        cache.file("a", "app.yaml");   // toujours en cache : deux lectures en tout (s1, s2)
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(2)).find("t1", "a");
    }

    /** Un thread interrompu n'attend pas : refus, et l'interruption reste visible de l'appelant. */
    @Test
    void anInterruptedCallerIsRefusedAndStaysInterrupted() {
        snapshotOf("a", "s", 10);
        Thread.currentThread().interrupt();
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> useCase.file("a", "app.yaml"))
                    .isInstanceOf(be.myrmacta.domain.promotion.model.UiAppBusyException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }
}
