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
    void aFileIsReturnedWithTheHashOfItsText() {
        installed("demo", "s1", Map.of("app.yaml", "id: demo\n", "screens/a.yaml", "x: 1\n"));
        var file = useCase.file("demo", "screens/a.yaml").orElseThrow();
        assertThat(file.path()).isEqualTo("screens/a.yaml");
        assertThat(file.text()).isEqualTo("x: 1\n");
        assertThat(file.sha256()).isEqualTo(BundleEntry.sha256("x: 1\n".getBytes(StandardCharsets.UTF_8)));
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
}
