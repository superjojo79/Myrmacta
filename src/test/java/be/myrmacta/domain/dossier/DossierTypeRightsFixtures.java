package be.myrmacta.domain.dossier;

import static org.mockito.Mockito.mock;

import be.myrmacta.domain.dossier.port.out.DossierTypeAclRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeGroupAclRepository;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;

/** Droits sans aucun groupe : pour les tests qui ne portent que sur les droits personnels. */
public final class DossierTypeRightsFixtures {

    private DossierTypeRightsFixtures() {}

    public static DossierTypeRights personalOnly(DossierTypeAclRepository personal) {
        return new DossierTypeRights(personal, mock(DossierTypeGroupAclRepository.class), mock(UserGroupsUseCase.class));
    }
}
