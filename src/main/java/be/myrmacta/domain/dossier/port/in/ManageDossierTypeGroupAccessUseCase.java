package be.myrmacta.domain.dossier.port.in;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.dossier.model.DossierTypeGroupAclEntry;
import java.util.List;

/** Droits des groupes sur un type de dossier, réservés à l'administrateur du tenant. */
public interface ManageDossierTypeGroupAccessUseCase {

    List<DossierTypeGroupAclEntry> list(String dossierTypeCode, AccessContext.User actor);

    void grant(String dossierTypeCode, String groupCode, DossierPermission permission, AccessContext.User actor);

    void revoke(String dossierTypeCode, String groupCode, AccessContext.User actor);
}
