package be.myrmacta.domain.dossier.port.out;

import be.myrmacta.domain.dossier.model.DossierTypeAclEntry;
import java.util.List;
import java.util.Optional;

public interface DossierTypeAclRepository {
    Optional<DossierTypeAclEntry> find(String tenantId, String dossierTypeCode, String subjectUserId);

    void save(DossierTypeAclEntry entry);

    void delete(String tenantId, String dossierTypeCode, String subjectUserId);

    /** Droits personnels accordés sur un type (§183, bilan de mise en service). */
    List<DossierTypeAclEntry> findByType(String tenantId, String dossierTypeCode);

    List<DossierTypeAclEntry> findBySubject(String tenantId, String subjectUserId);
}
