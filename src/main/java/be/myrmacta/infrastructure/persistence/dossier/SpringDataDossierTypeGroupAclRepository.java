package be.myrmacta.infrastructure.persistence.dossier;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface SpringDataDossierTypeGroupAclRepository extends JpaRepository<DossierTypeGroupAclJpaEntity, UUID> {
    Optional<DossierTypeGroupAclJpaEntity> findByTenantIdAndDossierTypeCodeAndGroupCode(
            String tenantId, String dossierTypeCode, String groupCode);

    List<DossierTypeGroupAclJpaEntity> findAllByTenantIdAndDossierTypeCodeOrderByGroupCode(
            String tenantId, String dossierTypeCode);

    List<DossierTypeGroupAclJpaEntity> findAllByTenantIdAndGroupCodeIn(String tenantId, Collection<String> groupCodes);

    void deleteByTenantIdAndDossierTypeCodeAndGroupCode(String tenantId, String dossierTypeCode, String groupCode);
}
