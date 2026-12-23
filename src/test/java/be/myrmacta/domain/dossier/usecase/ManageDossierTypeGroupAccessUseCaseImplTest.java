package be.myrmacta.domain.dossier.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.DossierTypeGroupAclEntry;
import be.myrmacta.domain.dossier.port.out.DossierTypeGroupAclRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.user.model.UserGroup;
import be.myrmacta.domain.user.port.out.UserGroupRepository;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ManageDossierTypeGroupAccessUseCaseImplTest {

    private static final String T = "tenant_dev";
    private static final AccessContext.User ADMIN = new AccessContext.User("admin", Set.of("TENANT_ADMIN"));
    private static final AccessContext.User OTHER = new AccessContext.User("u1", Set.of("WORKFLOW_ADMIN"));

    private final DossierTypeRepository types = mock(DossierTypeRepository.class);
    private final DossierTypeGroupAclRepository acl = mock(DossierTypeGroupAclRepository.class);
    private final UserGroupRepository groups = mock(UserGroupRepository.class);
    private final ManageDossierTypeGroupAccessUseCaseImpl useCase =
            new ManageDossierTypeGroupAccessUseCaseImpl(T, types, acl, groups, new TenantAdminGuard());

    @BeforeEach
    void setUp() {
        when(types.findByCode(T, "SINISTRE")).thenReturn(Optional.of(DossierType.inherit(
                UUID.randomUUID(), T, "SINISTRE", "Sinistre", "wf", true, false, List.of())));
        when(groups.findByCode(T, "RH")).thenReturn(Optional.of(new UserGroup(T, "RH", "RH", null, Set.of())));
    }

    @Test
    void anAdminGrantsAGroup() {
        useCase.grant("SINISTRE", "RH", DossierPermission.EDIT, ADMIN);

        verify(acl).save(new DossierTypeGroupAclEntry(T, "SINISTRE", "RH", DossierPermission.EDIT));
    }

    @Test
    void anUnknownTypeIsRefused() {
        assertThatThrownBy(() -> useCase.grant("ABSENT", "RH", DossierPermission.VIEW, ADMIN))
                .isInstanceOf(DossierNotFoundException.class);
        verify(acl, never()).save(any());
    }

    @Test
    void anUnknownGroupIsRefused() {
        assertThatThrownBy(() -> useCase.grant("SINISTRE", "ABSENT", DossierPermission.VIEW, ADMIN))
                .isInstanceOf(DossierNotFoundException.class);
        verify(acl, never()).save(any());
    }

    @Test
    void anAdminListsAndRevokes() {
        var entry = new DossierTypeGroupAclEntry(T, "SINISTRE", "RH", DossierPermission.VIEW);
        when(acl.findByType(T, "SINISTRE")).thenReturn(List.of(entry));

        assertThat(useCase.list("SINISTRE", ADMIN)).containsExactly(entry);
        useCase.revoke("SINISTRE", "RH", ADMIN);
        verify(acl).delete(T, "SINISTRE", "RH");
    }

    @Test
    void onlyATenantAdminManagesGroupAccess() {
        assertThatThrownBy(() -> useCase.grant("SINISTRE", "RH", DossierPermission.VIEW, OTHER))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.revoke("SINISTRE", "RH", OTHER)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.list("SINISTRE", OTHER)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(acl);
    }
}
