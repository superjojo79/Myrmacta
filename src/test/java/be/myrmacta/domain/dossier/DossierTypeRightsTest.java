package be.myrmacta.domain.dossier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.dossier.model.DossierTypeAclEntry;
import be.myrmacta.domain.dossier.model.DossierTypeGroupAclEntry;
import be.myrmacta.domain.dossier.port.out.DossierTypeAclRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeGroupAclRepository;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Droits effectifs sur un type de dossier : union des droits personnels et de groupe. */
class DossierTypeRightsTest {

    private static final String T = "tenant_dev";

    private final DossierTypeAclRepository personal = mock(DossierTypeAclRepository.class);
    private final DossierTypeGroupAclRepository byGroup = mock(DossierTypeGroupAclRepository.class);
    private final UserGroupsUseCase groups = mock(UserGroupsUseCase.class);
    private final DossierTypeRights rights = new DossierTypeRights(personal, byGroup, groups);

    @BeforeEach
    void setUp() {
        when(groups.groupsOf(anyString())).thenReturn(Set.of());
    }

    private void personalGrant(DossierPermission permission) {
        when(personal.find(T, "SINISTRE", "u1"))
                .thenReturn(Optional.of(new DossierTypeAclEntry(T, "SINISTRE", "u1", permission)));
    }

    private void groupGrant(String group, DossierPermission permission) {
        when(byGroup.findByType(T, "SINISTRE"))
                .thenReturn(List.of(new DossierTypeGroupAclEntry(T, "SINISTRE", group, permission)));
    }

    @Test
    void memberGetsTheGroupPermission() {
        groupGrant("RH", DossierPermission.EDIT);
        when(groups.belongsToAny("u1", Set.of("RH"))).thenReturn(true);

        assertThat(rights.allows(T, "SINISTRE", "u1", DossierPermission.EDIT)).isTrue();
    }

    @Test
    void nonMemberGetsNothing() {
        groupGrant("RH", DossierPermission.EDIT);
        when(groups.belongsToAny("u1", Set.of("COMPTA"))).thenReturn(true);

        assertThat(rights.allows(T, "SINISTRE", "u1", DossierPermission.VIEW)).isFalse();
    }

    @Test
    void groupViewDoesNotAllowEdit() {
        groupGrant("RH", DossierPermission.VIEW);
        when(groups.belongsToAny("u1", Set.of("RH"))).thenReturn(true);

        assertThat(rights.allows(T, "SINISTRE", "u1", DossierPermission.VIEW)).isTrue();
        assertThat(rights.allows(T, "SINISTRE", "u1", DossierPermission.EDIT)).isFalse();
    }

    @Test
    void personalViewAndGroupEditAddUp() {
        personalGrant(DossierPermission.VIEW);
        groupGrant("RH", DossierPermission.EDIT);
        when(groups.belongsToAny("u1", Set.of("RH"))).thenReturn(true);

        assertThat(rights.allows(T, "SINISTRE", "u1", DossierPermission.EDIT)).isTrue();
    }

    @Test
    void membershipIsNotResolvedWhenPersonalGrantIsEnough() {
        personalGrant(DossierPermission.EDIT);

        assertThat(rights.allows(T, "SINISTRE", "u1", DossierPermission.EDIT)).isTrue();
        verify(groups, never()).belongsToAny(any(), anySet());
    }

    @Test
    void membershipIsNotResolvedWhenTheTypeHasNoGroupGrant() {
        assertThat(rights.allows(T, "SINISTRE", "u1", DossierPermission.VIEW)).isFalse();
        verify(groups, never()).belongsToAny(any(), anySet());
    }

    @Test
    void viewableTypesAreTheUnionOfPersonalAndGroupGrants() {
        when(personal.findBySubject(T, "u1"))
                .thenReturn(List.of(new DossierTypeAclEntry(T, "SINISTRE", "u1", DossierPermission.VIEW)));
        when(groups.groupsOf("u1")).thenReturn(Set.of("RH"));
        when(byGroup.findByGroups(T, Set.of("RH")))
                .thenReturn(List.of(new DossierTypeGroupAclEntry(T, "CONGE", "RH", DossierPermission.EDIT)));

        assertThat(rights.viewableTypes(T, "u1")).containsExactlyInAnyOrder("SINISTRE", "CONGE");
    }

    @Test
    void viewableTypesOfAUserWithoutGroupAreThePersonalOnes() {
        assertThat(rights.viewableTypes(T, "u1")).isEmpty();
        verify(byGroup, never()).findByGroups(any(), any());
    }
}
