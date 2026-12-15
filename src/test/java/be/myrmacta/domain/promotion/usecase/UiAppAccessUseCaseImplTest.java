package be.myrmacta.domain.promotion.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.promotion.model.UiAppNotFoundException;
import be.myrmacta.domain.promotion.port.in.UiAppAccessUseCase;
import be.myrmacta.domain.promotion.port.out.UiAppAccessRepository;
import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import be.myrmacta.domain.user.model.UserGroup;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UiAppAccessUseCaseImplTest {

    private final UiAppRepository apps = mock(UiAppRepository.class);
    private final UiAppAccessRepository access = mock(UiAppAccessRepository.class);
    private final UserGroupsUseCase groups = mock(UserGroupsUseCase.class);
    private final UiAppAccessUseCaseImpl useCase = new UiAppAccessUseCaseImpl("t1", apps, access, groups);

    @BeforeEach
    void setUp() {
        when(apps.exists("t1", "demo")).thenReturn(true);
        when(apps.versions("t1")).thenReturn(new TreeMap<>(Map.of("demo", 3, "zeta", 1)));
        when(groups.list()).thenReturn(List.of(new UserGroup("t1", "RH", "RH", null, Set.of()), new UserGroup("t1", "IT", "IT", null, Set.of())));
    }

    @Test
    void listsEveryInterfaceInOrderWithItsGroupsAndNoGroupMeansEmpty() {
        when(access.all("t1")).thenReturn(Map.of("demo", Set.of("RH")));
        var list = useCase.list();
        assertThat(list).extracting("appId").containsExactly("demo", "zeta");
        assertThat(list.get(0).version()).isEqualTo(3);
        assertThat(list.get(0).groups()).containsExactly("RH");
        assertThat(list.get(1).groups()).isEmpty();
    }

    @Test
    void setsTheGroupsOfAnExistingInterface() {
        var result = useCase.setGroups("demo", Set.of("RH", "IT"));
        assertThat(result.appId()).isEqualTo("demo");
        assertThat(result.version()).isEqualTo(3);
        assertThat(result.groups()).containsExactlyInAnyOrder("RH", "IT");
        verify(access).replace("t1", "demo", Set.of("RH", "IT"));
        // retirer tout accès est permis
        assertThat(useCase.setGroups("demo", Set.of()).groups()).isEmpty();
        verify(access).replace("t1", "demo", Set.of());
    }

    @Test
    void refusesAnAbsentOrMalformedInterface() {
        for (String id : new String[] {"ghost", null, "", "Demo", "../x"}) {
            assertThatThrownBy(() -> useCase.setGroups(id, Set.of("RH"))).as(String.valueOf(id)).isInstanceOf(UiAppNotFoundException.class);
        }
        verify(access, never()).replace(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void refusesUnknownGroupsMalformedCodesAndNull() {
        for (Set<String> bad : List.of(Set.of("GHOST"), Set.of("rh"), Set.of("RH", "GHOST"))) {
            assertThatThrownBy(() -> useCase.setGroups("demo", bad)).as(bad.toString()).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> useCase.setGroups("demo", null)).isInstanceOf(IllegalArgumentException.class);
        verify(access, never()).replace(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void theNumberOfGroupsIsBoundedAtFiftyAccepted_FiftyOneRefused() {
        var codes = new java.util.ArrayList<UserGroup>();
        var fifty = new java.util.HashSet<String>();
        for (int i = 0; i < UiAppAccessUseCase.MAX_GROUPS + 1; i++) {
            String code = "G" + i;
            codes.add(new UserGroup("t1", code, code, null, Set.of()));
            fifty.add(code);
        }
        when(groups.list()).thenReturn(codes);
        var atLimit = new java.util.HashSet<>(fifty);
        atLimit.remove("G50");
        assertThat(useCase.setGroups("demo", atLimit).groups()).hasSize(UiAppAccessUseCase.MAX_GROUPS);
        assertThatThrownBy(() -> useCase.setGroups("demo", fifty)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anInterfaceRemovedMeanwhileIsNotFound() {
        when(apps.versions("t1")).thenReturn(new TreeMap<>());
        assertThatThrownBy(() -> useCase.setGroups("demo", Set.of("RH"))).isInstanceOf(UiAppNotFoundException.class);
    }
}
