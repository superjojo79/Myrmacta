package be.myrmacta.domain.dossier.port.out;

import be.myrmacta.domain.dossier.model.DossierTypeGroupAclEntry;
import java.util.List;
import java.util.Set;

public interface DossierTypeGroupAclRepository {

    /** Droits de groupe d'un type, triés par code de groupe. */
    List<DossierTypeGroupAclEntry> findByType(String tenantId, String dossierTypeCode);

    List<DossierTypeGroupAclEntry> findByGroups(String tenantId, Set<String> groupCodes);

    /** Accorde le droit ou remplace celui que le groupe avait déjà sur le type. */
    void save(DossierTypeGroupAclEntry entry);

    void delete(String tenantId, String dossierTypeCode, String groupCode);
}
