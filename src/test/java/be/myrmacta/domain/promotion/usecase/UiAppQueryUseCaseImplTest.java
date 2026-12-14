package be.myrmacta.domain.promotion.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.promotion.port.out.UiAppRepository;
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
}
